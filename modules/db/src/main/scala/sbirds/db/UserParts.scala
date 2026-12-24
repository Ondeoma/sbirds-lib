package sbirds.db

import sbirds.shared.ApiTokenDto

import cats.effect.*
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*

import java.time.Instant
import java.util.UUID

/*
 * 各サービスの UserStore で同じ形の SQL. 使うものだけを混ぜる:
 *   final class UserStore(xa: Transactor[IO]) extends SessionTxStore(xa) with UserAdmin with UserGroups with ApiKeys
 * 表の名前は app_user・session・user_group・group_member・api_key・api_token・user_avatar. 形の違うものはサービスで書く.
 */

/** 利用者の登録・自分の設定・管理者による変更（app_user）. */
trait UserAdmin { this: TxStore =>

  /**
   * まだログインしたことのない IdP の利用者を、共有などの候補に出せるよう先に登録する（すでにあれば何もしない）.
   * ログインしたときに、名前・アイコンなどを IdP の値にする.
   */
  def preRegister(sub: String, name: String, email: Option[String]): IO[Unit] = tx(
    sql"""insert into app_user (id, sub, name, email) values (${UUID.randomUUID()}, $sub, $name, $email)
          on conflict (sub) do nothing""".update.run
  ).void

  /** 自分の表示名（空なら変えない）とタイムゾーンを変える. */
  def updateMe(id: UUID, name: Option[String], timezone: Option[String]): IO[Unit] =
    tx(setUser(id, UserAdmin.meSets(name, timezone)).void)

  /** app_user の列を書き換える（sets が空なら何もせず 0）. */
  protected def setUser(id: UUID, sets: List[Fragment], only: Fragment = Fragment.empty): ConnectionIO[Int] =
    if sets.isEmpty then 0.pure[ConnectionIO]
    else (fr"update app_user" ++ Sql.set(sets) ++ fr"where id = $id" ++ only).update.run

  /** 管理者が変えられる利用者を絞る条件（`and …`. エージェント専用アカウントを除くサービスが上書きする）. */
  protected def updatable: Fragment = Fragment.empty

  /** 無効にしたときに、同じトランザクションで行うこと（セッションは消したあと）. */
  protected def onDisabled(id: UUID): ConnectionIO[Unit] = ().pure[ConnectionIO]

  /** 管理者による変更. 無効にしたらセッションも消す. いない利用者なら false. */
  def update(id: UUID, isAdmin: Option[Boolean], disabled: Option[Boolean]): IO[Boolean] =
    tx(updateUser(id, isAdmin, disabled))

  /** update の中身. extra はサービスごとの列（容量の上限など）. */
  protected def updateUser(id: UUID,
                           isAdmin: Option[Boolean],
                           disabled: Option[Boolean],
                           extra: List[Fragment] = Nil): ConnectionIO[Boolean] = {
    val sets = List(isAdmin.map(v => fr"is_admin = $v"), disabled.map(v => fr"disabled = $v")).flatten ++ extra
    if sets.isEmpty then sql"select exists(select 1 from app_user where id = $id)".query[Boolean].unique
    else
      for {
        n <- setUser(id, sets, updatable)
        _ <- if n > 0 && disabled.contains(true) then
          sql"delete from session where user_id = $id".update.run *> onDisabled(id)
        else ().pure[ConnectionIO]
      } yield n > 0
  }
}

object UserAdmin {

  /** 使える人の条件（管理者が無効にしていない・IdP で止めていない）. a は app_user の別名（コードに書いた定数だけを渡す）. */
  def usable(a: String): Fragment = Fragment.const(s"(not $a.disabled and $a.idp_revoked_at is null)")

  /** 自分の設定の書き換え（サービスが列を足すとき、UserAdmin.setUser と使う）. */
  def meSets(name: Option[String], timezone: Option[String]): List[Fragment] =
    List(name.map(_.trim).filter(_.nonEmpty).map(v => fr"name = $v"), timezone.map(v => fr"timezone = $v")).flatten
}

/** IdP のグループ（user_group(id, name unique)・group_member(group_id, user_id)）. */
trait UserGroups { this: TxStore =>

  /** その人のグループを names に合わせる（無いグループは作る）. */
  def syncGroups(userId: UUID, names: List[String]): IO[Unit] = tx {
    // 同時のログインで同じグループを更新し合って止まらないよう、並びをそろえる
    val ns = names.map(_.trim).filter(_.nonEmpty).distinct.sorted
    for {
      ids <- ns.traverse(n =>
        sql"""insert into user_group (id, name) values (${UUID.randomUUID()}, $n)
              on conflict (name) do update set name = excluded.name returning id""".query[UUID].unique
      )
      _ <- sql"delete from group_member where user_id = $userId".update.run
      _ <- ids.traverse_(g =>
        sql"insert into group_member (group_id, user_id) values ($g, $userId) on conflict do nothing".update.run
      )
    } yield ()
  }
}

/** API キー（api_key(id, user_id, last_used_at, revoked_at, …)）. 発行・一覧・照合は列がサービスごとに違うので、サービスで書く. */
trait ApiKeys { this: TxStore =>

  /** 自分のキーを失効させる. 無い・もう失効しているなら false. */
  def revokeKey(userId: UUID, id: UUID): IO[Boolean] = tx(
    sql"update api_key set revoked_at = now() where id = $id and user_id = $userId and revoked_at is null".update.run
      .map(_ > 0)
  )

  /** 最後に使った時刻を残す（書き込みを減らすため、1 分に 1 回まで）. */
  protected def touchKey(id: UUID, now: Instant): ConnectionIO[Int] =
    sql"""update api_key set last_used_at = $now
          where id = $id and (last_used_at is null or last_used_at < $now - interval '1 minute')""".update.run
}

/** 個人の API トークン（api_token(id, user_id, name, prefix, token_hash, scope, created_at, expires_at, last_used_at, revoked_at)）. */
trait ApiTokenRows { this: TxStore =>

  /** OAuth の認可で発行したトークンを持つサービスは、その列（oauth_client）. 無ければ null. */
  protected def oauthClient: Fragment = fr0"null::text"

  /** 一覧・失効の対象を絞る条件（`and …`）. */
  protected def ownTokens: Fragment = Fragment.empty

  private type Row = (UUID, String, String, String, Instant, Option[Instant], Option[Instant], Option[String])

  private def cols = fr"id, name, prefix, scope, created_at, expires_at, last_used_at," ++ oauthClient ++ fr0" "

  private def dto(t: Row): ApiTokenDto =
    ApiTokenDto(t._1, t._2, t._3, t._4, t._5.toString, t._6.map(_.toString), t._7.map(_.toString), t._8)

  def createToken(userId: UUID,
                  name: String,
                  prefix: String,
                  hash: Array[Byte],
                  scope: String,
                  expires: Option[Instant]): IO[ApiTokenDto] = tx(
    (fr"""insert into api_token (id, user_id, name, prefix, token_hash, scope, expires_at)
          values (${UUID.randomUUID()}, $userId, $name, $prefix, $hash, $scope, $expires) returning""" ++ cols)
      .query[Row].unique.map(dto)
  )

  /** 失効していないもの（期限切れも含む. 画面で期限切れと分かるように）. */
  def tokens(userId: UUID): IO[List[ApiTokenDto]] = tx(
    (fr"select" ++ cols ++ fr"from api_token where user_id = $userId and revoked_at is null" ++ ownTokens ++
      fr"order by created_at desc").query[Row].to[List].map(_.map(dto))
  )

  /** 自分のトークンを失効させる. 無い・もう失効しているなら false. */
  def revokeToken(userId: UUID, id: UUID): IO[Boolean] = tx(
    (fr"update api_token set revoked_at = now() where id = $id and user_id = $userId and revoked_at is null" ++
      ownTokens).update.run.map(_ > 0)
  )
}

/**
 * アイコンを DB（user_avatar）に保存するサービスの SQL. app_user.avatar_url はいつも IdP の値で、
 * 保存した画像の版（app_user.avatar_version）があれば、表示のときに URL を組む（[[SavedAvatar.url]]）.
 */
trait SavedAvatar { this: TxStore =>

  /** アイコンを保存する（版を1つ進める）. */
  def saveAvatar(id: UUID, contentType: String, data: Array[Byte]): IO[Unit] = tx(
    sql"""insert into user_avatar (user_id, content_type, data) values ($id, $contentType, $data)
          on conflict (user_id) do update set content_type = excluded.content_type, data = excluded.data, updated_at = now()""".update.run *>
      sql"update app_user set avatar_version = coalesce(avatar_version, 0) + 1 where id = $id".update.run.void
  )

  /** 保存したアイコンを消す（IdP の画像に戻る）. */
  def deleteAvatar(id: UUID): IO[Unit] = tx(
    sql"delete from user_avatar where user_id = $id".update.run *>
      sql"update app_user set avatar_version = null where id = $id".update.run.void
  )

  /**
   * アイコンを sruru に送ったあと、IdP のアイコンの URL に版を付け直す（sruru のアイコンは決まった URL でブラウザに控えられるので、
   * ほかの人の画面でもすぐ新しい画像になるように）. IdP のアイコンがまだ無いときはそのまま（次のログインで入る）.
   */
  def bustIdpAvatar(id: UUID, at: Instant): IO[Unit] = tx(IdpAvatar.bustUrl(id, at)).void

  /** 保存したアイコン（種類, 中身）. */
  def avatar(id: UUID): IO[Option[(String, Array[Byte])]] =
    tx(sql"select content_type, data from user_avatar where user_id = $id".query[(String, Array[Byte])].option)
}

/** app_user（別名 a. コードに書いた定数だけを渡す）の列の式. */
object SavedAvatar {

  /**
   * 表示するアイコンの URL. 保存したアイコンがあれば /api/users/{id}/avatar?v={版}（版を変えるとブラウザのキャッシュが切り替わる）.
   * アイコンを sruru と連携しているあいだは、保存したアイコンを使わず IdP のアイコンを出す（呼ぶたびに今の連携の有無で組む）.
   */
  def url(a: String): Fragment = fr"(case when" ++ IdpAvatar.useLocal ++ Fragment.const(
    s" and $a.avatar_version is not null then '/api/users/' || $a.id || '/avatar?v=' || $a.avatar_version else $a.avatar_url end)"
  )

  /** 自分のアイコンを保存して、それを表示しているか（連携中は false）. */
  def uploaded(a: String): Fragment =
    fr0"(" ++ IdpAvatar.useLocal ++ Fragment.const(s" and $a.avatar_version is not null)")
}

/** アイコンをオブジェクトストレージに保存するサービスの SQL（app_user の avatar_key・avatar_url・idp_avatar_url）. */
trait KeyedAvatar { this: TxStore =>

  /** 保存したアイコンのキー. */
  def avatarKey(id: UUID): IO[Option[String]] = tx(avatarKeyC(id))

  /** アイコンを差し替える（url が None なら IdP の画像に戻す）. 前のキー（消してよいもの）を返す. */
  def setAvatar(id: UUID, key: Option[String], url: Option[String]): IO[Option[String]] = tx(setAvatarC(id, key, url))

  private def avatarKeyC(id: UUID): ConnectionIO[Option[String]] =
    sql"select avatar_key from app_user where id = $id".query[Option[String]].option.map(_.flatten)

  protected def setAvatarC(id: UUID, key: Option[String], url: Option[String]): ConnectionIO[Option[String]] =
    for {
      old <- avatarKeyC(id)
      _ <-
        sql"update app_user set avatar_key = $key, avatar_url = coalesce($url, idp_avatar_url) where id = $id".update.run
    } yield old
}

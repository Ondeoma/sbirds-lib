package sbirds.push

import cats.effect.*
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*

import sbirds.auth.SecretBox

import java.util.UUID

/**
 * プッシュ通知の購読と VAPID の鍵（テーブル push_subscription・push_config. マイグレーションは db モジュール）.
 * VAPID の秘密鍵は box（サービスの SecretBox）で暗号化して持つ. 前の版の平文・前の鍵の値は、読んだときに今の鍵の v2 に書き直す.
 * box が None（APP_SECRET が決まっていない開発用の起動など. 乱数の鍵だと再起動で開けなくなる）なら平文のまま持つ.
 * 別のユーザーがすでに購読している端末（endpoint）は上書きしない（乗っ取りを防ぐ）.
 * maxPerUser: ユーザーごとの購読の上限（既定は 20. 古いものから消す. None なら数えない）.
 */
final class PushStore(xa: Transactor[IO],
                      box: Option[SecretBox],
                      maxPerUser: Option[Int] = Some(PushStore.DefaultMaxPerUser)) {

  private def tx[A](c: ConnectionIO[A]): IO[A] = c.transact(xa)

  /**
   * VAPID の鍵. なければ作って保存する（複数ノードで同時に起動しても1つに決まる）.
   * 秘密鍵が平文（前の版）・前の鍵の値なら、今の鍵で暗号化して書き直す. 開けなければ起動を止める（APP_SECRET の取り違え）.
   */
  def vapidKeys: IO[VapidKeys] = {
    val fresh = WebPush.generateKeys()
    val load = for {
      _ <- sql"""insert into push_config (id, vapid_public, vapid_private)
                 values (1, ${fresh.publicKey}, ${PushStore.seal(box, fresh.privateKey)})
                 on conflict (id) do nothing""".update.run
      row <-
        sql"select vapid_public, vapid_private from push_config where id = 1 for update".query[(String, String)].unique
      (pub, stored) = row
      priv <- PushStore.open(box, stored).liftTo[ConnectionIO](new IllegalStateException(
        "VAPID の秘密鍵を開けません（APP_SECRET が違う可能性があります）"
      ))
      _ <- if box.exists(_.needsRewrite(stored)) then
        sql"update push_config set vapid_private = ${PushStore.seal(box, priv)} where id = 1".update.run.void
      else ().pure[ConnectionIO]
    } yield VapidKeys(pub, priv)
    tx(load)
  }

  def subscribe(userId: UUID, s: Subscription, userAgent: Option[String]): IO[Unit] = {
    val insert =
      sql"""insert into push_subscription (id, user_id, endpoint, p256dh, auth, user_agent) values (${UUID.randomUUID()}, $userId, ${s.endpoint}, ${s.p256dh}, ${s.auth}, $userAgent)"""
    val upsert = insert ++
      fr"""on conflict (endpoint) do update set p256dh = excluded.p256dh, auth = excluded.auth, user_agent = excluded.user_agent, created_at = now()
          where push_subscription.user_id = excluded.user_id"""
    val limit = maxPerUser.fold(().pure[ConnectionIO])(n =>
      sql"""delete from push_subscription where user_id = $userId and id not in
            (select id from push_subscription where user_id = $userId order by created_at desc limit $n)""".update.run.void
    )
    tx(upsert.update.run *> limit)
  }

  def unsubscribe(userId: UUID, endpoint: String): IO[Unit] =
    tx(sql"delete from push_subscription where user_id = $userId and endpoint = $endpoint".update.run.void)

  def forUser(userId: UUID): IO[List[Subscription]] =
    tx(sql"select endpoint, p256dh, auth from push_subscription where user_id = $userId".query[Subscription].to[List])

  /**
   * 通知の個人設定の表（push_pref. 起動のときに作る. 各サービスのマイグレーションに書かなくてよいよう、lib が受け持つ.
   * user_id はサービスのユーザーの ID. ユーザーの表の名前がサービスで違うので外部キーは付けない）.
   */
  def ensurePrefs: IO[Unit] =
    tx(sql"create table if not exists push_pref (user_id uuid primary key, open_mode text not null)".update.run.void)

  /** 通知をクリックしたときの開き方（PushOpen. 決めていなければ None）. */
  def openMode(userId: UUID): IO[Option[String]] =
    tx(sql"select open_mode from push_pref where user_id = $userId".query[String].option)

  def setOpenMode(userId: UUID, mode: String): IO[Unit] = tx(
    sql"""insert into push_pref (user_id, open_mode) values ($userId, $mode)
          on conflict (user_id) do update set open_mode = excluded.open_mode""".update.run.void
  )

  def count(userId: UUID): IO[Int] =
    tx(sql"select count(*) from push_subscription where user_id = $userId".query[Int].unique)

  /** プッシュのサービスが「もう無い」と答えた購読を消す. */
  def remove(endpoint: String): IO[Unit] =
    tx(sql"delete from push_subscription where endpoint = $endpoint".update.run.void)

  def touch(endpoint: String): IO[Unit] =
    tx(sql"update push_subscription set last_used_at = now() where endpoint = $endpoint".update.run.void)
}

object PushStore {

  /** ユーザーごとの購読の上限の既定. */
  val DefaultMaxPerUser: Int = 20

  /** VAPID の秘密鍵の暗号化の文脈（AAD）. */
  val PrivateContext: String = SecretBox.context("push_config", "vapid_private", 1)

  /** 保存した秘密鍵を開く. 暗号文（v1:・v2:）は box で開き、それ以外は前の版の平文（base64url の 43 文字）として読む. */
  private[push] def open(box: Option[SecretBox], stored: String): Option[String] =
    if stored.startsWith("v2:") || stored.startsWith("v1:") then box.flatMap(_.decrypt(stored, PrivateContext))
    else Some(stored).filter(_.matches("[A-Za-z0-9_-]{43}"))

  private def seal(box: Option[SecretBox], priv: String): String = box.fold(priv)(_.encrypt(priv, PrivateContext))
}

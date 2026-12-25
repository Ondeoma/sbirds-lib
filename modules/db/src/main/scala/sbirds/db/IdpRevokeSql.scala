package sbirds.db

import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import sbirds.auth.IdpProfile
import sbirds.shared.AgentAccounts

import java.util.UUID

/**
 * IdP（sruru）で使えなくなった利用者を止める・戻す、変わった値を写す SQL（各サービスの `UserEventHandler` の DB の部分）.
 * 表と列の名前だけをサービスごとに変える. 名前は Fragment.const でそのまま SQL に埋めるので、コードに書いた定数だけを渡す
 * （外からの値は入れない. 識別子の形でなければ作るときに失敗する）.
 *
 * 利用者の表には、IdP で止めた印の列（既定は idp_revoked_at timestamptz・idp_revoked_reason text）がある.
 * どれも何度呼んでも同じ結果になり、知らない sub は何もしない. トランザクションはサービスの側で掛ける（`tx(idp.revoke(...))`）.
 *
 * @param users       利用者の表
 * @param id          利用者の表の主キー（uuid）
 * @param sub         利用者の表の OIDC の sub
 * @param sessions    画面のセッションの表（止めるときに、その人の行を消す）
 * @param sessionUser セッションの表の、利用者の ID の列
 * @param revokedAt   IdP で止めた時刻の列
 * @param reason      IdP で止めた理由の列
 * @param touch       止める・戻す・値を写すときに now() を入れる列（updated_at など. 無ければ None）
 * @param skip        真なら IdP の利用者として扱わない boolean の列（サービスの利用者など. 止めず、照らし合わせにも入れない）
 */
final case class IdpRevokeSql(users: String = "app_user",
                              id: String = "id",
                              sub: String = "sub",
                              sessions: String = "session",
                              sessionUser: String = "user_id",
                              revokedAt: String = "idp_revoked_at",
                              reason: String = "idp_revoked_reason",
                              touch: Option[String] = None,
                              skip: Option[String] = None) {

  (List(users, id, sub, sessions, sessionUser, revokedAt, reason) ++ touch ++ skip).foreach(n =>
    require(IdpRevokeSql.Ident.matches(n), s"表・列の名前の形ではありません: $n")
  )

  private def c(n: String): Fragment = Fragment.const(n)
  private val skipped: Fragment = skip.fold(Fragment.empty)(s => fr"and not" ++ c(s))
  private val touched: Fragment = touch.fold(Fragment.empty)(t => fr"," ++ c(t) ++ fr"= now()")

  /**
   * 止める: 印を付け（付いていれば時刻はそのまま. 理由は今回の値にする）、画面のセッションを消す.
   * 止めた人の ID と、今回はじめて止めたか（newly）を返す（知らない sub・skip の人は None）.
   * トークンは消さない（使うたびに印を見て断る. IdP で戻せば、そのまま使える）.
   */
  def revoke(sub: String, reason: String): ConnectionIO[Option[IdpRevokeSql.Revoked]] =
    (fr"select" ++ c(id) ++ fr"," ++ c(revokedAt) ++ fr"is null from" ++ c(users) ++ fr"where" ++ c(this.sub) ++
      fr"= $sub" ++ skipped ++ fr"for update")
      .query[(UUID, Boolean)].option.flatMap(_.traverse { (uid, newly) =>
        (fr"update" ++ c(users) ++ fr"set" ++ c(revokedAt) ++ fr"= coalesce(" ++ c(revokedAt) ++ fr", now())," ++
          c(this.reason) ++ fr"= $reason" ++ touched ++ fr"where" ++ c(id) ++ fr"= $uid").update.run *>
          (fr"delete from" ++ c(sessions) ++ fr"where" ++ c(sessionUser) ++ fr"= $uid").update.run
            .as(IdpRevokeSql.Revoked(uid, newly))
      })

  /** 戻す: IdP で止めた印だけを外す（管理者が付けた disabled などは変えない）. 印を外した人の ID を返す（印が無ければ None）. */
  def restore(sub: String): ConnectionIO[Option[UUID]] =
    (fr"update" ++ c(users) ++ fr"set" ++ c(revokedAt) ++ fr"= null," ++ c(reason) ++ fr"= null" ++ touched ++
      fr"where" ++ c(this.sub) ++ fr"= $sub and" ++ c(revokedAt) ++ fr"is not null returning" ++ c(id))
      .query[UUID].option

  /**
   * 値が変わった: 名前・メールアドレス・アイコンの URL（name・email・avatar_url の列）を、ログインを待たずに合わせる（`UserEventHandler.updated`）.
   * 無い値は今のまま. 合わせた人の ID を返す（知らない sub・skip の人・エージェント専用アカウントは何もせず None）.
   * sruru の picture は画像を変えても同じ URL なので、変わった時刻を版に付ける. http(s) でない picture は使わない.
   *
   * @param copied       保存したアイコンの URL を avatar_url に書き込むサービスか（`IdpAvatar.Copied`. idp_avatar_url・avatar_key の列がある）
   * @param trustedEmail メールアドレスを使ってよいか. false なら、ログインで確かめ済みのものだけを使うサービスと同じく、メールアドレスを外す
   *                     （メールアドレスから作った名前にも変えない）
   */
  def update(sub: String,
             p: IdpProfile,
             copied: Boolean = false,
             trustedEmail: Boolean = true): ConnectionIO[Option[UUID]] = {
    val picture = p.picture.filter(u => u.startsWith("https://") || u.startsWith("http://"))
      .map(u => p.updatedAt.fold(u)(IdpAvatar.bust(u, _)))
    val sets = List(
      p.name.filter(n => trustedEmail || !p.email.contains(n)).map(v => fr"name = $v"),
      p.email.map(v => fr"email = ${Option.when(trustedEmail)(v)}"),
      picture.map(v => if copied then IdpAvatar.Copied.setPicture(fr0"$v::text") else fr"avatar_url = $v")
    ).flatten
    if sets.isEmpty || AgentAccounts.isAgent(sub) then none[UUID].pure[ConnectionIO]
    else
      (fr"update" ++ c(users) ++ Sql.set(sets) ++ touched ++ fr"where" ++ c(this.sub) ++ fr"= $sub" ++ skipped ++
        fr"returning" ++ c(id)).query[UUID].option
  }

  /**
   * 照らし合わせ（`UserReconciler`）に渡す sub の一覧（止めた人も含める. 戻すため）. sub の順に並べる.
   * excludePrefixes で始まる sub（手元のログイン `dev:` など、IdP の人でないもの）と、skip の人は除く.
   * where は、さらに除くための条件（例: `fr"not is_bot"`. サービスのコードで作ったものだけを渡す）.
   */
  def subs(excludePrefixes: List[String] = List(IdpRevokeSql.DevPrefix),
           where: Option[Fragment] = None): ConnectionIO[List[String]] = {
    val conds = excludePrefixes.map(p => c(sub) ++ fr"not like ${p + "%"}") ++
      skip.map(s => fr"not" ++ c(s)) ++ where
    (fr"select" ++ c(sub) ++ fr"from" ++ c(users) ++ Sql.whereAnd(conds) ++ fr"order by" ++ c(sub))
      .query[String].to[List]
  }
}

object IdpRevokeSql {

  /** 止めた人（newly: 今回はじめて止めた. 監査ログなどを状態が変わったときだけ残すため）. */
  final case class Revoked(id: UUID, newly: Boolean)

  /** 開発用のログイン（DevIdp・手元のログイン）の sub の頭. */
  val DevPrefix = "dev:"

  /** 表・列の名前の形（Fragment.const で埋める名前の確認に使う）. */
  val Ident = "[A-Za-z_][A-Za-z0-9_]*".r
}

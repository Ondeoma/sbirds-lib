package sbirds.db

import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*

import java.util.UUID

/**
 * 利用者の表から、表示名と IdP（sruru）の sub を読む SQL. sruru の sub はどのアプリにも同じ値なので、
 * サービスの間で「同じ人か」を照らすのに使う（OAuth の許可の画面・連携のトークンの持ち主の確認）.
 * 名前は Fragment.const でそのまま SQL に埋めるので、コードに書いた定数だけを渡す（識別子の形でなければ作るときに失敗する）.
 * sub が空・null の利用者（管理者が先に作った人など）は sub を None にする.
 */
final case class AccountSql(users: String = "app_user", id: String = "id", sub: String = "sub", name: String = "name") {

  List(users, id, sub, name).foreach(n => require(IdpRevokeSql.Ident.matches(n), s"表・列の名前の形ではありません: $n"))

  private def c(n: String): Fragment = Fragment.const(n)

  /** (表示名, sub). 知らない利用者は None. */
  def account(uid: UUID): ConnectionIO[Option[(String, Option[String])]] =
    (fr"select" ++ c(name) ++ fr", nullif(" ++ c(sub) ++ fr", '') from" ++ c(users) ++ fr"where" ++ c(id) ++ fr"= $uid")
      .query[(String, Option[String])].option

  /** sub（知らない利用者・sub の無い利用者は None）. */
  def subOf(uid: UUID): ConnectionIO[Option[String]] = account(uid).map(_.flatMap(_._2))
}

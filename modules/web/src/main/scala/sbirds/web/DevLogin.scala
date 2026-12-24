package sbirds.web

import io.circe.Json
import io.circe.syntax.*
import org.scalajs.dom
import sbirds.shared.SafePath

import scala.concurrent.Future
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue

/** 開発用のログイン（POST /auth/dev-login. DEV_LOGIN=true で IdP の設定が無い環境だけで使える）. parts/LoginCard.st が使う. */
object DevLogin {

  private object Api extends ApiBase {
    // ログイン画面を開いたまま失敗を出す
    override protected def stayOnUnauthorized: Boolean = true
  }

  private def param(k: String): Option[String] =
    Option(new dom.URLSearchParams(dom.window.location.search).get(k))

  /** ログインの後に戻る先（?returnTo=. 同じサイトのパスだけ）. */
  def returnTo: String = SafePath.orElse(param("returnTo"))

  /** ログアウトして来たか（?loggedOut=）. */
  def loggedOut: Boolean = param("loggedOut").isDefined

  /** IdP でのログインの URL. */
  def oidcUrl: String = "/auth/login?returnTo=" + Api.enc(returnTo)

  /** ログインする. 戻り先を返す（サーバーが redirect を返したらそれ）. */
  def login(name: String, email: String, admin: Option[Boolean], groups: Option[List[String]]): Future[String] =
    Api.post[Json](
      "/auth/dev-login",
      Json.obj(
        "name" -> name.asJson,
        "email" -> email.asJson,
        "admin" -> admin.asJson,
        "groups" -> groups.asJson,
        "returnTo" -> returnTo.asJson
      ).dropNullValues
    ).map(j => SafePath.orElse(j.hcursor.get[String]("redirect").toOption, returnTo))
}

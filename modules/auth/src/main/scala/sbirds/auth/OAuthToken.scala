package sbirds.auth

import cats.effect.*
import io.circe.Json
import io.circe.parser.parse
import org.http4s.*
import org.http4s.client.Client
import org.http4s.headers.{Accept, Authorization}

import scala.concurrent.duration.*

/**
 * OAuth のトークンの入口の応答. expiresIn は秒、idToken は OIDC の ID トークン（あれば）.
 * scope は応答に無ければ空. sub は sbirds の OAuth の提供側（OAuthProvider）が足す拡張の項目で、トークンの持ち主の IdP の sub
 * （古い版の提供側・ほかの OAuth の提供側は返さないので None）.
 */
final case class TokenResponse(access: String,
                               refresh: Option[String],
                               scope: String,
                               expiresIn: Option[Long],
                               idToken: Option[String] = None,
                               sub: Option[String] = None) {

  /** 期限（ミリ秒）. 応答に期限がなければ1時間. */
  def expiresAt(nowMillis: Long): Long = nowMillis + expiresIn.getOrElse(3600L) * 1000
}

/**
 * OAuth のトークンの入口への POST（認可コード・refresh token・client credentials・JWT bearer の共通）.
 * 応答の本文は maxBytes まで読む. 失敗は文言（相手の error_description か error を 300 文字まで. 例外の文・内部のホスト名は入れない）.
 */
object OAuthToken {

  /** クライアントの認証（HTTP Basic）. */
  def basic(clientId: String, clientSecret: String): Authorization =
    Authorization(BasicCredentials(clientId, clientSecret))

  def request(http: Client[IO],
              url: String,
              form: UrlForm,
              auth: Option[Authorization] = None,
              timeout: FiniteDuration = 30.seconds,
              maxBytes: Long = 1024 * 1024): IO[Either[String, TokenResponse]] =
    Uri.fromString(url).fold(
      _ => IO.pure(Left(s"トークンの入口の URL が正しくありません: $url")),
      uri => send(http, uri, form, auth, timeout, maxBytes)
    )

  def send(http: Client[IO],
           uri: Uri,
           form: UrlForm,
           auth: Option[Authorization] = None,
           timeout: FiniteDuration = 30.seconds,
           maxBytes: Long = 1024 * 1024): IO[Either[String, TokenResponse]] = {
    val req = Request[IO](Method.POST, uri).withEntity(form).putHeaders(Accept(MediaType.application.json))
    http.run(auth.fold(req)(req.putHeaders(_)))
      .use(r => r.body.take(maxBytes).through(fs2.text.utf8.decode).compile.string.map(r.status -> _))
      .timeout(timeout).attempt.map {
        case Left(e) => Left(s"トークンの入口に接続できませんでした（${e.getClass.getSimpleName}）")
        case Right((st, body)) => parsed(st, body)
      }
  }

  /** 応答を読む（成功の状態で access_token があるときだけ Right）. */
  private[auth] def parsed(st: Status, body: String): Either[String, TokenResponse] = {
    val c = parse(body).getOrElse(Json.obj()).hcursor
    c.get[String]("access_token").toOption.filter(t => t.nonEmpty && st.isSuccess)
      .map(t =>
        TokenResponse(
          t,
          c.get[String]("refresh_token").toOption,
          c.get[String]("scope").getOrElse(""),
          c.get[Long]("expires_in").toOption,
          c.get[String]("id_token").toOption,
          c.get[String]("sub").toOption.filter(_.nonEmpty)
        )
      )
      .toRight {
        val why = c.get[String]("error_description").orElse(c.get[String]("error")).getOrElse("").take(300)
        s"トークンを受け取れませんでした（${st.code}${if why.isEmpty then "" else " " + why}）"
      }
  }
}

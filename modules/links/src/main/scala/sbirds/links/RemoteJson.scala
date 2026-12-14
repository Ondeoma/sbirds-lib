package sbirds.links

import cats.effect.*
import io.circe.Json
import org.http4s.*
import org.http4s.client.Client
import org.http4s.headers.Authorization
import sbirds.shared.ErrorCode

/**
 * 兄弟のサービスの JSON の API を、トークンを自分で持って呼ぶ（LinkClient.call は integration_token に保存した本人のトークンで呼ぶ版）.
 * 失敗は (HTTP のステータス, 文言). 文言は相手の {"error": …}（無ければ状態の名前）、接続できなければ 502
 * （理由は code でログにだけ出す. 接続先のホスト名などは利用者に見せない）.
 */
object RemoteJson {

  def run(http: Client[IO], req: Request[IO], service: String, code: ErrorCode): IO[Either[(Int, String), Json]] =
    http.run(req).use { r =>
      r.bodyText.compile.string.map { s =>
        val j = if (s.isEmpty) Json.Null else io.circe.parser.parse(s).getOrElse(Json.fromString(s.take(300)))
        if (r.status.isSuccess) Right(j)
        else Left(r.status.code -> j.hcursor.get[String]("error").getOrElse(r.status.reason))
      }
    }.handleErrorWith(e =>
      sbirds.observe.Log.report(code, s"$service: $e", e).as(Left(502 -> s"$service に接続できません"))
    )

  def bearer(token: String): Authorization = Authorization(Credentials.Token(AuthScheme.Bearer, token))
}

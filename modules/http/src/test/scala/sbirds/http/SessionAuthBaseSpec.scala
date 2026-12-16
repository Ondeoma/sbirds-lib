package sbirds.http

import cats.effect.*
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.headers.{Authorization, Cookie}
import sbirds.auth.Crypto

import java.time.Instant
import scala.concurrent.duration.*

/** SessionAuthBase: Bearer と Cookie の振り分け・アプリの名前・取り消し. */
class SessionAuthBaseSpec extends CatsEffectSuite {

  private class Auth(strict: Boolean, deleted: Ref[IO, List[String]])
    extends SessionAuthBase[String](new SessionCookie("sid", false, 1.hour), _.startsWith("key_"), strict) {
    private def hex(h: Array[Byte]) = h.map("%02x".format(_)).mkString
    protected def findKey(hash: Array[Byte], req: Request[IO], now: Instant) =
      IO.pure(Option.when(hex(hash) == hex(Crypto.sha256("key_ok")))("key:" + SessionAuthBase.mcp(req, "X-Mcp")))
    protected def findSession(hash: Array[Byte], now: Instant) =
      IO.pure(Option.when(hex(hash) == hex(Crypto.sha256("sess")))("session"))
    protected def sessionClaims(hash: Array[Byte]) = IO.pure(Some("""{"sbirds_apps":{"x":"エックス"}}"""))
    protected def deleteSession(hash: Array[Byte]) = deleted.update(hex(hash) :: _)
  }

  private def req(bearer: Option[String] = None, cookie: Option[String] = None, path: String = "/api/x") = {
    val r0 = Request[IO](uri = Uri.unsafeFromString(path))
    val r1 = bearer.fold(r0)(b => r0.putHeaders(Authorization(Credentials.Token(AuthScheme.Bearer, b))))
    cookie.fold(r1)(c => r1.putHeaders(Cookie(RequestCookie("sid", c))))
  }

  test("Bearer のキーなら findKey、無ければ Cookie. 形の違う Bearer は strict なら断り、そうでなければ Cookie を見る") {
    for {
      d <- Ref.of[IO, List[String]](Nil)
      strict = new Auth(true, d)
      loose = new Auth(false, d)
      a <- strict.fromRequest(req(Some("key_ok")))
      b <- strict.fromRequest(req(Some("key_ok"), path = "/mcp"))
      c <- strict.fromRequest(req(cookie = Some("sess")))
      e <- strict.fromRequest(req(Some("other"), Some("sess")))
      f <- loose.fromRequest(req(Some("other"), Some("sess")))
      g <- strict.fromRequest(req(cookie = Some("")))
      n1 <- strict.appNames(req(Some("key_ok"), Some("sess")))
      n2 <- loose.appNames(req(cookie = Some("sess")))
      _ <- loose.revoke(req(cookie = Some("sess")))
      _ <- loose.drop(req(cookie = Some("sess")))
      _ <- loose.drop(req())
      del <- d.get
    } yield {
      assertEquals(
        (a, b, c, e, f, g),
        (Some("key:false"), Some("key:true"), Some("session"), None, Some("session"), None)
      )
      assertEquals(strict.bearer(req(Some("other"))), Some("other"))
      assertEquals(loose.bearer(req(Some("other"))), None)
      assertEquals(n1, Map.empty)
      assert(n2.nonEmpty, n2)
      assertEquals(del.size, 2) // revoke と drop（Cookie の無い drop は何もしない）
    }
  }

  test("MCP のアクセストークン（JWT）: 確かめられれば findOAuth で持ち主を引く. 確かめられなければ Cookie にも落とさない") {
    val iss = "https://auth.example.test"
    val res = "https://svc.example.test/mcp"
    val key = sbirds.auth.Jose.generate(sbirds.auth.JwsAlg.RS256)
    val now = Instant.now()
    def jwt(aud: String): String = sbirds.auth.Jose.sign(
      sbirds.auth.JwsAlg.RS256,
      "k1",
      key.getPrivate,
      io.circe.Json.obj(
        "iss" -> io.circe.Json.fromString(iss),
        "sub" -> io.circe.Json.fromString("taro"),
        "aud" -> io.circe.Json.fromString(aud),
        "scope" -> io.circe.Json.fromString("svc:read svc:write"),
        "exp" -> io.circe.Json.fromLong(now.getEpochSecond + 600)
      ),
      "at+jwt"
    )
    final class WithOAuth(d: Ref[IO, List[String]]) extends Auth(true, d) {
      override protected def mcpTokens =
        Some(new sbirds.auth.McpAccessTokens(
          iss,
          res,
          t => IO.pure(sbirds.auth.Jose.verifyWith(t, key.getPublic).map(_ => ()))
        ))
      override protected def findOAuth(g: sbirds.auth.McpGrant, req: Request[IO]) =
        IO.pure(Some(s"oauth:${g.sub}:${g.canWrite}"))
    }
    for {
      d <- Ref.of[IO, List[String]](Nil)
      a = new WithOAuth(d)
      ok <- a.fromRequest(req(Some(jwt(res)), path = "/mcp"))
      wrong <- a.fromRequest(req(Some(jwt("https://other.example.test/mcp")), Some("sess")))
      key <- a.fromRequest(req(Some("key_ok")))
      // 確かめるものを持たないサービスは、JWT を受け付けない
      none <- new Auth(true, d).fromRequest(req(Some(jwt(res))))
    } yield assertEquals((ok, wrong, key, none), (Some("oauth:taro:true"), None, Some("key:false"), None))
  }
}

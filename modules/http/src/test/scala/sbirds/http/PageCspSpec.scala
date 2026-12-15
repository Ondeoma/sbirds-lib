package sbirds.http

import cats.effect.*
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.implicits.*
import sbirds.shared.{AppError, LibErrorCode}

/** Spa.pageCsp・origin・httpOrigin と Errors.recovered. */
class PageCspSpec extends CatsEffectSuite {

  private given org.typelevel.log4cats.LoggerFactory[IO] = org.typelevel.log4cats.noop.NoOpFactory[IO]

  private val html = "<html><head><script>var t = 1</script></head></html>"
  private val hash = Spa.inlineScriptHashes(html).mkString
  private val sso = SecurityHeaders.ssoOrigin.fold("")(" " + _)

  test("scriptOnlyCsp: default-src を持たず、base の後ろに script-src だけを付ける") {
    assertEquals(
      Spa.scriptOnlyCsp(
        html,
        "frame-ancestors 'self'; base-uri 'self'; object-src 'none'",
        List("https://office.example.com"),
        Some("https://rum.example.com")
      ),
      s"frame-ancestors 'self'; base-uri 'self'; object-src 'none'; script-src 'self' $hash https://office.example.com " +
        "https://rum.example.com"
    )
    assertEquals(Spa.scriptOnlyCsp(html, "base-uri 'self'"), s"base-uri 'self'; script-src 'self' $hash")
  }

  test("pageCsp: 既定（frame-ancestors の後ろに form-action）") {
    assertEquals(
      Spa.pageCsp(html, Some("https://rum.example.com"), Some("http://localhost:9100")),
      s"default-src 'self'; script-src 'self' $hash https://rum.example.com; style-src 'self' 'unsafe-inline'; " +
        s"img-src 'self' data: blob: https: http://localhost:9100; connect-src 'self' https://rum.example.com$sso; " +
        "object-src 'none'; base-uri 'self'; frame-ancestors 'none'; form-action 'self'"
    )
  }

  test("pageCsp: 画像を絞る・font-src を足す・埋め込み・form-action を先に") {
    assertEquals(
      Spa.pageCsp(
        html,
        None,
        img = "'self' data: blob:",
        afterImg = List("font-src 'self' data:"),
        frameAncestors = "*",
        formActionLast = false
      ),
      s"default-src 'self'; script-src 'self' $hash; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; " +
        s"font-src 'self' data:; connect-src 'self'$sso; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors *"
    )
  }

  test("origin・httpOrigin") {
    assertEquals(Spa.origin("http://localhost:9100/realms/x"), Some("http://localhost:9100"))
    assertEquals(Spa.origin("https://idp.example.com"), Some("https://idp.example.com"))
    assertEquals(Spa.origin("not a url"), None)
    assertEquals(Spa.httpOrigin(Some("http://localhost:9100/realms/x")), Some("http://localhost:9100"))
    assertEquals(Spa.httpOrigin(Some("https://idp.example.com")), None)
    assertEquals(Spa.httpOrigin(None), None)
  }

  test("Errors.recovered: 本文が読めなければ 400、それ以外は 500") {
    def run(e: Throwable, where: Option[MessageFailure => String] = None) =
      Errors.recovered(HttpApp[IO](_ => IO.raiseError(e)), LibErrorCode.BadBody, LibErrorCode.Unexpected, where)
        .run(Request[IO](Method.POST, uri"/x")).flatMap(r => r.as[String].map(r.status -> _))
    for {
      bad <- run(MalformedMessageBodyFailure("secret-in-body"))
      badW <- run(MalformedMessageBodyFailure("secret-in-body"), Some(_ => "の形式"))
      boom <- run(new RuntimeException("boom"))
      app <- run(AppError(LibErrorCode.TooLarge))
    } yield {
      assertEquals(bad._1, Status.BadRequest)
      assert(!bad._2.contains("secret-in-body"), bad._2)
      assertEquals(badW._1, Status.BadRequest)
      assertEquals(boom._1, Status.InternalServerError)
      assert(!boom._2.contains("boom"), boom._2)
      assertEquals(app._1.code, LibErrorCode.TooLarge.status)
    }
  }
}

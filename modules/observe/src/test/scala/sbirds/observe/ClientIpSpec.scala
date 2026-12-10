package sbirds.observe

import cats.effect.IO
import com.comcast.ip4s.*
import org.http4s.*
import org.http4s.implicits.*

class ClientIpSpec extends munit.FunSuite {

  private def req(peer: String, xff: Option[String]): Request[IO] = {
    val r = Request[IO](Method.GET, uri"/api/x")
      .withAttribute(
        Request.Keys.ConnectionInfo,
        Request.Connection(
          SocketAddress(ip"10.0.0.2", port"8080"),
          SocketAddress(IpAddress.fromString(peer).get, port"50000"),
          secure = false
        )
      )
    xff.fold(r)(v => r.putHeaders("X-Forwarded-For" -> v))
  }

  test("アクセスログの既定は接続元だけ（X-Forwarded-For は好きな値を書けるので見ない）") {
    assertEquals(HttpTelemetry.defaultClientIp(req("203.0.113.5", Some("1.2.3.4"))), Some("203.0.113.5"))
  }

  test("信じるプロキシを経たときだけ X-Forwarded-For を右からたどる") {
    val proxies = List(Cidr(ip"10.0.0.0", 8))
    val f = HttpTelemetry.trustedClientIp(proxies)
    assertEquals(f(req("10.0.0.9", Some("1.2.3.4, 198.51.100.7"))), Some("198.51.100.7"))
    assertEquals(f(req("203.0.113.5", Some("1.2.3.4"))), Some("203.0.113.5"))
  }
}

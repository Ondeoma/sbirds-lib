package sbirds.http

import cats.effect.*
import fs2.Stream
import munit.CatsEffectSuite

import scala.concurrent.duration.*

class SseSpec extends CatsEffectSuite {

  test("最初につなぎ直しの間隔を送り、続けて知らせを流す") {
    val r = Sse.response("t", IO.pure(true))(Stream(Sse.event("change"), Sse.raw("x", "1")))
    assertEquals(r.headers.get(org.typelevel.ci.CIString("Cache-Control")).map(_.head.value), Some("no-cache"))
    r.bodyText.compile.string.timeout(5.seconds).map { s =>
      assert(s.contains("retry: 5000"), s)
      assert(s.indexOf("event: change") < s.indexOf("event: x"), s)
    }
  }

  test("使えなくなった人の接続は切る. 確かめるのに失敗しただけでは切らない") {
    for {
      n <- Ref[IO].of(0)
      // 1・2 回目は失敗、3 回目で使えない
      alive = n.updateAndGet(_ + 1).flatMap(i => if i < 3 then IO.raiseError(new Exception("db")) else IO.pure(false))
      _ <- Sse.response("t", alive, recheck = 20.millis)(Stream.never[IO]).body.compile.drain.timeout(5.seconds)
      _ <- n.get.assertEquals(3)
    } yield ()
  }
}

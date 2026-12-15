package sbirds.http

import cats.effect.*
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.dsl.io.*
import org.http4s.implicits.*
import org.typelevel.ci.CIString

/** /api/… の応答だけに Cache-Control: no-store を付ける（SecurityHeaders.noStore）. */
class NoStoreSpec extends CatsEffectSuite {

  private val app = SecurityHeaders.noStore(HttpRoutes.of[IO] { case _ => Ok("x") }).orNotFound

  private def cache(path: String): IO[Option[String]] =
    app.run(Request[IO](Method.GET, Uri.unsafeFromString(path))).map(_.headers.get(CIString("Cache-Control")).map(
      _.head.value
    ))

  test("/api/… には付け、ほかの画面・ファイルには付けない") {
    for {
      a <- cache("/api/secrets")
      b <- cache("/assets/app.js")
      c <- cache("/apis")
    } yield {
      assertEquals(a, Some("no-store"))
      assertEquals(b, None)
      assertEquals(c, None)
    }
  }
}

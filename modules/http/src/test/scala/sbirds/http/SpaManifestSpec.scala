package sbirds.http

import cats.effect.*
import io.circe.jawn.parse
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.implicits.*
import org.typelevel.ci.CIString
import sbirds.auth.AppNames

import java.nio.file.Files

class SpaManifestSpec extends CatsEffectSuite {

  private given org.typelevel.log4cats.LoggerFactory[IO] = org.typelevel.log4cats.noop.NoOpFactory[IO]

  private val dir = {
    val d = Files.createTempDirectory("spa")
    Files.writeString(d.resolve("index.html"), "<html></html>")
    Files.writeString(
      d.resolve("manifest.webmanifest"),
      """{"name":"stui","short_name":"stui","start_url":"/","display":"standalone"}"""
    )
    d.toString
  }

  private def get(path: String, names: Map[String, String]): IO[Response[IO]] =
    Spa
      .routes(dir, Spa.startsWith("api"), appNames = _ => IO.pure(names))
      .orNotFound
      .run(Request[IO](Method.GET, Uri.unsafeFromString(path)))

  private def header(r: Response[IO], name: String) = r.headers.get(CIString(name)).map(_.head.value)

  test("manifest: ログイン中なら name・short_name を sruru の表示名にする（ほかの項目は残す）") {
    for {
      r <- get("/manifest.webmanifest", Map(AppNames.SelfKey -> "チャット", "skea" -> "タスク"))
      body <- r.as[String]
    } yield {
      assertEquals(r.status, Status.Ok)
      val c = parse(body).toOption.get.hcursor
      assertEquals(c.get[String]("name").toOption, Some("チャット"))
      assertEquals(c.get[String]("short_name").toOption, Some("チャット"))
      assertEquals(c.get[String]("display").toOption, Some("standalone"))
      assert(header(r, "Content-Type").exists(_.startsWith("application/manifest+json")))
      assertEquals(header(r, "Cache-Control"), Some("private, no-cache"))
      assertEquals(header(r, "Vary"), Some("Cookie"))
    }
  }

  test("manifest: 表示名が無ければ（ログインしていない）ファイルのまま") {
    for {
      r <- get("/manifest.webmanifest", Map.empty)
      body <- r.as[String]
    } yield {
      assertEquals(r.status, Status.Ok)
      assertEquals(parse(body).toOption.get.hcursor.get[String]("name").toOption, Some("stui"))
      assertEquals(header(r, "Cache-Control"), Some("private, no-cache"))
    }
  }

  test("manifest: 表示名が空白だけならファイルのまま、ほかのパスには影響しない") {
    for {
      r <- get("/manifest.webmanifest", Map(AppNames.SelfKey -> "  "))
      body <- r.as[String]
      idx <- get("/c/x", Map(AppNames.SelfKey -> "チャット"))
    } yield {
      assertEquals(parse(body).toOption.get.hcursor.get[String]("name").toOption, Some("stui"))
      assertEquals(idx.status, Status.Ok)
      // 画面（index.html）は表示名を <title> に入れるので、人ごとの応答になる（SpaTitleSpec）
      assertEquals(header(idx, "Cache-Control"), Some("private, no-cache"))
    }
  }

  test("renameManifest: JSON でなければ None") {
    assertEquals(Spa.renameManifest("not json", "x"), None)
    assertEquals(Spa.renameManifest("[1]", "x"), None)
  }
}

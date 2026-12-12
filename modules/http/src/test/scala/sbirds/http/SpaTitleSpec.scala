package sbirds.http

import cats.effect.*
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.implicits.*
import org.typelevel.ci.CIString
import sbirds.auth.AppNames

import java.nio.file.Files

class SpaTitleSpec extends CatsEffectSuite {

  private given org.typelevel.log4cats.LoggerFactory[IO] = org.typelevel.log4cats.noop.NoOpFactory[IO]

  private val html =
    """<html><head><title>skea</title>
      |<link rel="icon" href="/favicon.svg" type="image/svg+xml"/>
      |<link rel="icon" href="/favicon.ico" sizes="16x16 32x32 48x48"/>
      |<link rel="apple-touch-icon" href="/apple-touch-icon.png"/>
      |</head><body><div id="app"></div></body></html>""".stripMargin

  private val dir = {
    val d = Files.createTempDirectory("spa-title")
    Files.writeString(d.resolve("index.html"), html)
    Files.writeString(d.resolve("logo.svg"), "<svg></svg>")
    d.toString
  }

  private def get(path: String, names: Map[String, String], etag: Option[String] = None): IO[Response[IO]] = {
    val req = Request[IO](Method.GET, Uri.unsafeFromString(path))
    Spa
      .routes(dir, Spa.startsWith("api"), appNames = _ => IO.pure(names))
      .orNotFound
      .run(etag.fold(req)(e => req.putHeaders("If-None-Match" -> e)))
  }

  private def header(r: Response[IO], name: String) = r.headers.get(CIString(name)).map(_.head.value)

  test("index.html: 表示名があれば <title> をその名前にし、共有のキャッシュに置かせない") {
    for {
      r <- get("/tasks/1", Map(AppNames.SelfKey -> "タスク管理"))
      body <- r.as[String]
    } yield {
      assertEquals(r.status, Status.Ok)
      assert(body.contains("<title>タスク管理</title>"), body)
      assert(body.contains("<div id=\"app\"></div>"))
      assert(header(r, "Content-Type").exists(_.startsWith("text/html")))
      assertEquals(header(r, "Cache-Control"), Some("private, no-cache"))
      assertEquals(header(r, "Vary"), Some("Cookie"))
      assertEquals(header(r, "ETag"), None)
    }
  }

  test("index.html: / と /index.html も同じく差し替える") {
    for {
      a <- get("/", Map(AppNames.SelfKey -> "タスク管理")).flatMap(_.as[String])
      b <- get("/index.html", Map(AppNames.SelfKey -> "タスク管理")).flatMap(_.as[String])
    } yield {
      assert(a.contains("<title>タスク管理</title>"), a)
      assert(b.contains("<title>タスク管理</title>"), b)
    }
  }

  test("index.html: 表示名が無ければファイルのまま（ETag が前の版と同じでも、表示名があれば差し替えた本文を返す）") {
    for {
      plain <- get("/", Map.empty)
      body <- plain.as[String]
      named <- get("/", Map(AppNames.SelfKey -> "タスク管理"), header(plain, "ETag"))
    } yield {
      assertEquals(body, html)
      assertEquals(header(plain, "Cache-Control"), Some("no-cache"))
      assertEquals(named.status, Status.Ok)
    }
  }

  test("index.html: 表示名の HTML の特殊文字はエスケープする") {
    get("/", Map(AppNames.SelfKey -> "<b>A&B</b>")).flatMap(_.as[String]).map { b =>
      assert(b.contains("<title>&lt;b&gt;A&amp;B&lt;/b&gt;</title>"), b)
    }
  }

  test("ほかのファイル・API のパスは差し替えない") {
    for {
      logo <- get("/logo.svg", Map(AppNames.SelfKey -> "タスク管理"))
      body <- logo.as[String]
      api <- get("/api/x", Map(AppNames.SelfKey -> "タスク管理"))
    } yield {
      assertEquals(body, "<svg></svg>")
      assertEquals(api.status, Status.NotFound)
    }
  }

  test("retitle: 最初の <title> だけを替え、無ければそのまま") {
    assertEquals(Spa.retitle("<title>a</title><title>b</title>", "x"), "<title>x</title><title>b</title>")
    assertEquals(Spa.retitle("<TITLE>\n a \n</TITLE>", "$1"), "<title>$1</title>")
    assertEquals(Spa.retitle("<html></html>", "x"), "<html></html>")
  }

  private val Logo = AppNames.LogoPrefix + AppNames.SelfKey

  test("index.html: ロゴがあればタブのアイコンをそのロゴ 1 つにする（apple-touch-icon はそのまま）") {
    for {
      r <- get("/", Map(Logo -> "https://idp/app-icons/1?v=2"))
      body <- r.as[String]
    } yield {
      assert(body.contains("""<link rel="icon" href="https://idp/app-icons/1?v=2"/>"""), body)
      assert(!body.contains("favicon"), body)
      assert(body.contains("apple-touch-icon.png"), body)
      assert(body.contains("<title>skea</title>"), body)
      assertEquals(header(r, "Cache-Control"), Some("private, no-cache"))
      assertEquals(header(r, "Vary"), Some("Cookie"))
    }
  }

  test("index.html: 表示名とロゴの両方を差し替える. http(s) とこのサーバーのパス以外のロゴは使わない") {
    for {
      both <- get("/", Map(AppNames.SelfKey -> "タスク管理", Logo -> "/brand-logos/x")).flatMap(_.as[String])
      bad <- get("/", Map(Logo -> "javascript:alert(1)"))
      badBody <- bad.as[String]
      proto <- get("/", Map(Logo -> "//evil/x")).flatMap(_.as[String])
    } yield {
      assert(both.contains("<title>タスク管理</title>"), both)
      assert(both.contains("""<link rel="icon" href="/brand-logos/x"/>"""), both)
      assertEquals(badBody, html)
      assertEquals(header(bad, "Cache-Control"), Some("no-cache"))
      assertEquals(proto, html)
    }
  }

  test("relink: アイコンの link をすべて 1 つにまとめ、URL をエスケープする. 無ければそのまま") {
    assertEquals(
      Spa.relink("""<link rel=icon href=a><LINK REL="shortcut icon" href="b">x""", "/l?a=1&b=\"2\""),
      "<link rel=\"icon\" href=\"/l?a=1&amp;b=&quot;2&quot;\"/>\nx"
    )
    assertEquals(
      Spa.relink("""<link rel="apple-touch-icon" href="a">""", "/l"),
      """<link rel="apple-touch-icon" href="a">"""
    )
  }
}

package sbirds.auth

import cats.effect.*
import cats.effect.unsafe.implicits.global
import io.circe.Json
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.client.Client
import org.http4s.headers.Authorization

import scala.concurrent.duration.*

class IdpDirectorySpec extends munit.FunSuite {

  private val cfg = OidcConfig("https://idp.example", "app id", "s+cret/=", "https://app.example/auth/callback")

  private def client(f: Request[IO] => IO[Response[IO]]): Client[IO] = Client.fromHttpApp(HttpApp(f))
  private def Ok(j: Json) = IO.pure(Response[IO](Status.Ok).withEntity(j))

  test("sruru の directory を Basic（URL エンコード）で呼び、sub・name・email を返す") {
    var seen: Option[Request[IO]] = None
    val http = client { req =>
      seen = Some(req)
      Ok(Json.obj("users" -> Json.arr(
        Json.obj(
          "sub" -> Json.fromString("taro"),
          "name" -> Json.fromString("山田 太郎"),
          "email" -> Json.fromString("taro@example.com")
        ),
        Json.obj("sub" -> Json.fromString("hanako"), "name" -> Json.fromString("花子"), "email" -> Json.Null),
        Json.obj("sub" -> Json.fromString(""), "name" -> Json.fromString("sub が空"))
      )))
    }
    val got = new IdpDirectory(http, Some(cfg)).search(" 山田 ", 5).unsafeRunSync()
    assertEquals(got, List(IdpUser("taro", "山田 太郎", Some("taro@example.com")), IdpUser("hanako", "花子", None)))
    val req = seen.get
    assertEquals(req.uri.path.renderString, "/api/directory/users")
    assertEquals(req.uri.query.params, Map("q" -> "山田", "limit" -> "5"))
    assertEquals(
      req.headers.get[Authorization].collect { case Authorization(BasicCredentials(u, p)) => (u, p) },
      Some(("app+id", "s%2Bcret%2F%3D"))
    )
  }

  test("q が空・OIDC なし・エラー・遅いときは空で、preload は見つかった人だけ登録する") {
    val ok = client(_ =>
      Ok(Json.obj("users" -> Json.arr(Json.obj("sub" -> Json.fromString("a"), "name" -> Json.fromString("A")))))
    )
    assertEquals(new IdpDirectory(ok, Some(cfg)).search("  ").unsafeRunSync(), Nil)
    assertEquals(new IdpDirectory(ok, None).search("a").unsafeRunSync(), Nil)
    assertEquals(
      new IdpDirectory(
        client(_ => IO.pure(Response[IO](Status.InternalServerError))),
        Some(cfg)
      ).search("a").unsafeRunSync(),
      Nil
    )
    assertEquals(new IdpDirectory(client(_ => IO.never), Some(cfg), 50.millis).search("a").unsafeRunSync(), Nil)
    assertEquals(IdpDirectory.none.search("a").unsafeRunSync(), Nil)
    var registered = List.empty[String]
    new IdpDirectory(ok, Some(cfg)).preload("a") { u =>
      IO { registered = u.sub :: registered } *> IO.raiseError(new RuntimeException("登録の失敗は飛ばす"))
    }.unsafeRunSync()
    assertEquals(registered, List("a"))
  }

  test("searchGroups: directory/groups を呼び、名前を返す. 失敗・q が空は空で、preloadGroups は見つかった名前を登録する") {
    var seen: Option[Request[IO]] = None
    val http = client { req =>
      seen = Some(req)
      Ok(Json.obj("groups" -> Json.arr(
        Json.obj("name" -> Json.fromString("営業部"), "description" -> Json.fromString("")),
        Json.obj("name" -> Json.fromString(""))
      )))
    }
    val dir = new IdpDirectory(http, Some(cfg))
    assertEquals(dir.searchGroups(" 営業 ", 7).unsafeRunSync(), List("営業部"))
    assertEquals(seen.get.uri.path.renderString, "/api/directory/groups")
    assertEquals(seen.get.uri.query.params, Map("q" -> "営業", "limit" -> "7"))
    assertEquals(dir.searchGroups(" ").unsafeRunSync(), Nil)
    assertEquals(
      new IdpDirectory(
        client(_ => IO.pure(Response[IO](Status.NotFound))),
        Some(cfg)
      ).searchGroups("a").unsafeRunSync(),
      Nil
    )
    assertEquals(IdpDirectory.none.searchGroups("a").unsafeRunSync(), Nil)
    var registered = List.empty[String]
    dir.preloadGroups("営業")(ns => IO { registered = ns } *> IO.raiseError(new RuntimeException("飛ばす"))).unsafeRunSync()
    assertEquals(registered, List("営業部"))
  }

  // ---------------------------------------------------------------- status（照らし合わせ）

  private def statusOf(r: IO[Response[IO]], to: FiniteDuration = 30.seconds) =
    new IdpDirectory(client(_ => r), Some(cfg), statusTimeout = to).status(List("a", "b"))

  test("status: POST・Basic・本文の subs で問い合わせ、active・revoked（理由）・unknown を返す") {
    var seen: Option[(Request[IO], Json)] = None
    val http = client { req =>
      req.as[Json].flatMap { body =>
        seen = Some((req, body))
        Ok(Json.obj("users" -> Json.arr(
          Json.obj("sub" -> Json.fromString("a"), "status" -> Json.fromString("active")),
          Json.obj(
            "sub" -> Json.fromString("b"),
            "status" -> Json.fromString("revoked"),
            "reason" -> Json.fromString("disabled")
          ),
          Json.obj("sub" -> Json.fromString("c"), "status" -> Json.fromString("unknown")),
          Json.obj("sub" -> Json.fromString("頼んでいない人"), "status" -> Json.fromString("active"))
        )))
      }
    }
    val got = new IdpDirectory(http, Some(cfg)).status(List("a", "b", "c", "a")).unsafeRunSync()
    assertEquals(
      got,
      Right(Map("a" -> IdpStatus.Active, "b" -> IdpStatus.Revoked("disabled"), "c" -> IdpStatus.Unknown))
    )
    val (req, body) = seen.get
    assertEquals(req.method, Method.POST)
    assertEquals(req.uri.path.renderString, "/api/directory/status")
    assertEquals(body, Json.obj("subs" -> Json.arr(Json.fromString("a"), Json.fromString("b"), Json.fromString("c"))))
    assertEquals(
      req.headers.get[Authorization].collect { case Authorization(BasicCredentials(u, p)) => (u, p) },
      Some(("app+id", "s%2Bcret%2F%3D"))
    )
  }

  test("status: 5xx・4xx・時間切れ・つながらない・形の誤り・OIDC なし・件数の超過は Left（空と混ぜない）") {
    val lefts = List(
      statusOf(IO.pure(Response[IO](Status.InternalServerError))),
      statusOf(IO.pure(Response[IO](Status.ServiceUnavailable))),
      statusOf(IO.pure(Response[IO](Status.Unauthorized))),
      statusOf(IO.never, 50.millis),
      statusOf(IO.raiseError(new java.net.ConnectException("refused"))),
      statusOf(Ok(Json.obj("x" -> Json.arr()))),
      statusOf(Ok(Json.obj("users" -> Json.arr(Json.obj(
        "sub" -> Json.fromString("a"),
        "status" -> Json.fromString("gone")
      ))))),
      statusOf(Ok(Json.obj("users" -> Json.arr(Json.obj(
        "sub" -> Json.fromString("a"),
        "status" -> Json.fromString("revoked")
      ))))),
      new IdpDirectory(client(_ => Ok(Json.obj("users" -> Json.arr()))), None).status(List("a")),
      new IdpDirectory(client(_ => Ok(Json.obj("users" -> Json.arr()))), Some(cfg))
        .status(List.tabulate(IdpDirectory.MaxStatusBatch + 1)(_.toString))
    ).map(_.unsafeRunSync())
    lefts.zipWithIndex.foreach((r, i) => assert(r.isLeft, s"$i: $r"))
    // 空の一覧は問い合わせずに空
    assertEquals(
      new IdpDirectory(client(_ => IO.raiseError(new RuntimeException("呼ばない"))), Some(cfg)).status(Nil)
        .unsafeRunSync(),
      Right(Map.empty)
    )
  }

  test("avatarSync: directory/settings を読む. OIDC なしは false、失敗・形の誤りは None") {
    val on = client(req =>
      if req.uri.path.renderString == "/api/directory/settings" then Ok(Json.obj("avatarSync" -> Json.True))
      else IO.pure(Response[IO](Status.NotFound))
    )
    assertEquals(new IdpDirectory(on, Some(cfg)).avatarSync.unsafeRunSync(), Some(true))
    assertEquals(new IdpDirectory(on, None).avatarSync.unsafeRunSync(), Some(false))
    val broken = client(_ => Ok(Json.obj()))
    assertEquals(new IdpDirectory(broken, Some(cfg)).avatarSync.unsafeRunSync(), None)
    val failing = client(_ => IO.pure(Response[IO](Status.InternalServerError)))
    assertEquals(new IdpDirectory(failing, Some(cfg)).avatarSync.unsafeRunSync(), None)
  }

  test("putAvatar・deleteAvatar: sub を付けて送り、失敗は sruru の文言を Left で返す") {
    var seen: List[(Method, String, Option[String], Option[String], Int)] = Nil
    val http = client { req =>
      req.body.compile.toVector.flatMap { b =>
        seen = seen :+
          (
            req.method,
            req.uri.path.renderString,
            req.uri.query.params.get("sub"),
            req.contentType.map(c => s"${c.mediaType.mainType}/${c.mediaType.subType}"),
            b.size
          )
        if req.uri.query.params.get("sub").contains("ng") then
          IO.pure(Response[IO](Status.Forbidden).withEntity(Json.obj("message" -> Json.fromString("連携していません"))))
        else IO.pure(Response[IO](Status.NoContent))
      }
    }
    val dir = new IdpDirectory(http, Some(cfg))
    assertEquals(dir.putAvatar("taro", Array[Byte](1, 2, 3), "image/png").unsafeRunSync(), Right(()))
    assertEquals(dir.deleteAvatar("taro").unsafeRunSync(), Right(()))
    assertEquals(dir.putAvatar("ng", Array[Byte](1), "image/png").unsafeRunSync(), Left("連携していません"))
    assertEquals(
      seen.take(2),
      List(
        (Method.PUT, "/api/directory/avatar", Some("taro"), Some("image/png"), 3),
        (Method.DELETE, "/api/directory/avatar", Some("taro"), None, 0)
      )
    )
    assert(new IdpDirectory(http, None).putAvatar("taro", Array[Byte](1), "image/png").unsafeRunSync().isLeft)
  }
}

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
}

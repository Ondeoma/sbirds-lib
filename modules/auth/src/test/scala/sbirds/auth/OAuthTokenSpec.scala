package sbirds.auth

import cats.effect.*
import io.circe.Json
import io.circe.syntax.*
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.client.Client
import org.http4s.headers.Authorization

/** トークンの入口への POST（本文・Basic・応答の読み方・失敗の文言）. */
class OAuthTokenSpec extends CatsEffectSuite {

  private def idp(status: Status, body: Json) = {
    val got = new java.util.concurrent.atomic.AtomicReference[(Request[IO], UrlForm)]()
    val http = Client.fromHttpApp(HttpApp[IO](r =>
      r.as[UrlForm].map(f => { got.set(r -> f); Response[IO](status).withEntity(body) })
    ))
    (http, got)
  }

  test("フォームと Basic を送り、access_token・refresh_token・scope・expires_in・id_token を読む") {
    val (http, got) = idp(
      Status.Ok,
      Json.obj(
        "access_token" -> "at".asJson,
        "refresh_token" -> "rt".asJson,
        "scope" -> "read write".asJson,
        "expires_in" -> 120.asJson,
        "id_token" -> "it".asJson
      )
    )
    OAuthToken.request(
      http,
      "https://idp.test/oauth/token",
      UrlForm("grant_type" -> "authorization_code", "code" -> "c"),
      Some(OAuthToken.basic("app", "s3cret"))
    ).map { r =>
      assertEquals(r, Right(TokenResponse("at", Some("rt"), "read write", Some(120L), Some("it"))))
      val (req, form) = got.get()
      assertEquals(form.getFirst("code"), Some("c"))
      assertEquals(req.headers.get[Authorization], Some(OAuthToken.basic("app", "s3cret")))
      assertEquals(r.map(_.expiresAt(1000L)), Right(121000L))
    }
  }

  test("失敗の状態や access_token の無い応答は Left（相手の error_description を添える）") {
    for {
      bad <- OAuthToken.request(
        idp(Status.BadRequest, Json.obj("error" -> "invalid_grant".asJson, "error_description" -> "期限切れ".asJson))._1,
        "https://idp.test/token",
        UrlForm()
      )
      empty <- OAuthToken.request(idp(Status.Ok, Json.obj())._1, "https://idp.test/token", UrlForm())
      url <- OAuthToken.request(idp(Status.Ok, Json.obj())._1, "::bad url::", UrlForm())
    } yield {
      assertEquals(bad, Left("トークンを受け取れませんでした（400 期限切れ）"))
      assertEquals(empty, Left("トークンを受け取れませんでした（200）"))
      assert(url.left.exists(_.startsWith("トークンの入口の URL が正しくありません")), url.toString)
    }
  }

  test("接続できないときは例外の種類だけを返す") {
    val down =
      Client[IO](_ => Resource.raiseError[IO, Response[IO], Throwable](new java.net.ConnectException("internal-host")))
    OAuthToken.request(down, "https://idp.test/token", UrlForm()).map(r =>
      assertEquals(r, Left("トークンの入口に接続できませんでした（ConnectException）"))
    )
  }
}

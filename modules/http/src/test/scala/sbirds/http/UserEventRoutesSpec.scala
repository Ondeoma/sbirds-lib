package sbirds.http

import cats.effect.*
import io.circe.Json
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.implicits.*
import io.circe.syntax.*
import sbirds.auth.{UserEventHandler, UserEvents}
import sbirds.devidp.FakeIdp

import java.time.Instant

class UserEventRoutesSpec extends CatsEffectSuite {

  /** 知らせの本文（FakeIdp の既定の利用者 u1. user-updated には名前を載せる）. */
  private def claims(now: Instant,
                     events: Json = FakeIdp.updatedEvent,
                     aud: Json = FakeIdp.clientId.asJson,
                     exp: Long = -1,
                     sub: String = "u1"): Json =
    FakeIdp.claims(sub, events, now, aud, Option.when(exp >= 0)(exp), Json.obj("name" -> "山田".asJson))

  private val now = Instant.now()

  /** 呼ばれた handler を記録する. fail なら失敗する. */
  private final class Recorder(log: Ref[IO, List[String]], fail: Boolean) extends UserEventHandler {
    private def rec(s: String) = log.update(s :: _) *> IO.raiseWhen(fail)(new RuntimeException("DB が落ちた"))
    def revoked(sub: String, reason: String) = rec(s"revoked $sub $reason")
    def restored(sub: String) = rec(s"restored $sub")
    override def updated(sub: String, claims: Json) = rec(s"updated $sub")
  }

  private def run(req: Request[IO], fail: Boolean = false): IO[(Response[IO], Option[String], List[String])] =
    for {
      (oidc, _) <- FakeIdp.oidcCounting()
      log <- Ref.of[IO, List[String]](Nil)
      app = UserEventRoutes(new UserEvents(oidc), new Recorder(log, fail)).orNotFound
      res <- app.run(req)
      code <- if res.status.isSuccess then IO.pure(None)
      else res.as[Json].map(_.hcursor.get[String]("code").toOption)
      calls <- log.get
    } yield (res, code, calls.reverse)

  private def post(form: UrlForm) = Request[IO](Method.POST, uri"/auth/user-events").withEntity(form)
  private def token(jwt: String) = post(UrlForm("user_update_token" -> jwt))

  test("user-updated は restored → updated を呼んで 204、user-revoked は revoked を呼んで 204") {
    for {
      (u, _, uc) <- run(token(FakeIdp.sign(claims(now))))
      (r, _, rc) <- run(token(FakeIdp.sign(claims(now, FakeIdp.revokedEvent("consent_revoked")))))
    } yield {
      assertEquals(u.status, Status.NoContent)
      assertEquals(uc, List("restored u1", "updated u1"))
      assertEquals(r.status, Status.NoContent)
      assertEquals(rc, List("revoked u1 consent_revoked"))
    }
  }

  test("本文の誤り（token なし・空・フォームでない）は 400（SBL-1006）、大きすぎる本文は 413") {
    val json = Request[IO](Method.POST, uri"/auth/user-events").withEntity(Json.obj("user_update_token" -> Json.Null))
    val big = post(UrlForm("user_update_token" -> ("x" * (UserEventRoutes.MaxBodyBytes.toInt + 1))))
    for {
      (none, c1, calls) <- run(post(UrlForm("other" -> "x")))
      (empty, c2, _) <- run(token(" "))
      (notForm, c3, _) <- run(json)
      (large, c4, _) <- run(big)
    } yield {
      assertEquals((none.status, c1), (Status.BadRequest, Some("SBL-1006")))
      assertEquals((empty.status, c2), (Status.BadRequest, Some("SBL-1006")))
      assertEquals((notForm.status, c3), (Status.BadRequest, Some("SBL-1006")))
      assertEquals((large.status, c4), (Status.PayloadTooLarge, Some("SBL-1005")))
      assertEquals(calls, Nil)
    }
  }

  test("JWT を確かめられなければ 401（SBL-1007）で、handler は呼ばない") {
    for {
      (bad, c1, calls) <- run(token(FakeIdp.sign(claims(now), forged = true)))
      (typ, c2, _) <- run(token(FakeIdp.sign(claims(now), typ = "JWT")))
      (junk, c3, _) <- run(token("not-a-jwt"))
    } yield {
      assertEquals((bad.status, c1), (Status.Unauthorized, Some("SBL-1007")))
      assertEquals((typ.status, c2), (Status.Unauthorized, Some("SBL-1007")))
      assertEquals((junk.status, c3), (Status.Unauthorized, Some("SBL-1007")))
      assertEquals(calls, Nil)
    }
  }

  test("handler の失敗・確かめの途中の例外は 500（SBL-9401. sruru が送り直す）") {
    val boom = UserEventRoutes.of(
      _ => IO.raiseError(new RuntimeException("JWKS を取れない")),
      new UserEventHandler {
        def revoked(sub: String, reason: String) = IO.unit
        def restored(sub: String) = IO.unit
      }
    ).orNotFound
    for {
      (failed, c1, calls) <- run(token(FakeIdp.sign(claims(now, FakeIdp.revokedEvent("deleted")))), fail = true)
      jwks <- boom.run(token("x"))
      c2 <- jwks.as[Json].map(_.hcursor.get[String]("code").toOption)
    } yield {
      assertEquals((failed.status, c1), (Status.InternalServerError, Some("SBL-9401")))
      assertEquals(calls, List("revoked u1 deleted"))
      assertEquals((jwks.status, c2), (Status.InternalServerError, Some("SBL-9401")))
    }
  }

  test("ほかのパス・GET は扱わない") {
    for {
      (oidc, _) <- FakeIdp.oidcCounting()
      routes = UserEventRoutes(
        oidc,
        new UserEventHandler {
          def revoked(sub: String, reason: String) = IO.unit
          def restored(sub: String) = IO.unit
        }
      )
      get <- routes.run(Request[IO](Method.GET, uri"/auth/user-events")).value
      other <- routes.run(Request[IO](Method.POST, uri"/auth/other")).value
    } yield {
      assertEquals(get, None)
      assertEquals(other, None)
    }
  }

  test("optional: OIDC があればつなぎ（偽の JWT は 401）、無ければ何もつながない") {
    val h = new UserEventHandler {
      def revoked(sub: String, reason: String) = IO.unit
      def restored(sub: String) = IO.unit
    }
    val req = FakeIdp.post(FakeIdp.revoked("u1", forged = true))
    for {
      oidc <- FakeIdp.oidc
      on <- UserEventRoutes.optional(Some(oidc), h).orNotFound.run(req)
      off <- UserEventRoutes.optional(None, h).orNotFound.run(req)
    } yield assertEquals((on.status, off.status), (Status.Unauthorized, Status.NotFound))
  }
}

package sbirds.auth

import cats.effect.*
import cats.syntax.all.*
import io.circe.Json
import io.circe.syntax.*
import munit.CatsEffectSuite
import sbirds.devidp.FakeIdp

import java.time.Instant

class UserEventsSpec extends CatsEffectSuite {

  /** 知らせの本文（FakeIdp の既定の利用者 u1. user-updated には名前を載せる）. */
  private def claims(now: Instant,
                     events: Json = FakeIdp.updatedEvent,
                     aud: Json = FakeIdp.clientId.asJson,
                     exp: Long = -1,
                     sub: String = "u1"): Json =
    FakeIdp.claims(sub, events, now, aud, Option.when(exp >= 0)(exp), Json.obj("name" -> "山田".asJson))

  private val now = Instant.parse("2026-12-11T00:00:00Z")

  private def verify(jwt: String): IO[(Either[String, UserEvent], Int)] =
    FakeIdp.oidcCounting().flatMap { (oidc, fetched) =>
      new UserEvents(oidc, IO.pure(now)).verify(jwt).flatMap(r => fetched.get.map((r, _)))
    }

  test("正しい user-updated は Updated（claims 付き）・user-revoked は Revoked（理由付き）") {
    for {
      (u, _) <- verify(FakeIdp.sign(claims(now)))
      (r, _) <- verify(FakeIdp.sign(claims(now, FakeIdp.revokedEvent("access_removed"))))
      (a, _) <- verify(FakeIdp.sign(claims(now), typ = "application/secevent+jwt"))
    } yield {
      assertEquals(u, Right(UserEvent.Updated("u1", Json.obj("name" -> "山田".asJson))))
      assertEquals(r, Right(UserEvent.Revoked("u1", "access_removed")))
      assert(a.isRight, a)
    }
  }

  private def verifyWith(oidc: OidcClient)(jwt: String) = new UserEvents(oidc, IO.pure(now)).verify(jwt)

  test("署名の誤りは断る（取ったばかりの JWKS は取り直さない. 間隔が過ぎていれば取り直してから断る）") {
    for {
      (r, fetched) <- verify(FakeIdp.sign(claims(now), forged = true))
      (oidc, n) <- FakeIdp.oidcCounting(scala.concurrent.duration.Duration.Zero)
      r2 <- verifyWith(oidc)(FakeIdp.sign(claims(now), forged = true))
      fetched2 <- n.get
    } yield {
      assert(r.isLeft, r)
      assertEquals(fetched, 1)
      assert(r2.isLeft, r2)
      assertEquals(fetched2, 2)
    }
  }

  test("偽の kid の JWT を続けて送っても、JWKS の取り直しは間隔に 1 回だけ（IdP への負荷の踏み台にさせない）") {
    import scala.concurrent.duration.*
    val fake = (1 to 10).toList.map(i => FakeIdp.sign(claims(now), kid = s"fake-$i"))
    for {
      (oidc, n) <- FakeIdp.oidcCounting(300.millis)
      ok <- verifyWith(oidc)(FakeIdp.sign(claims(now)))
      first <- n.get
      _ <- IO.sleep(400.millis)
      rs <- fake.traverse(verifyWith(oidc))
      after <- n.get
      // 既定（60 秒）なら、最初に取った後は取り直さない
      (dflt, m) <- FakeIdp.oidcCounting()
      rs2 <- fake.traverse(verifyWith(dflt))
      dfltFetched <- m.get
    } yield {
      assert(ok.isRight, ok)
      assertEquals(first, 1)
      rs.foreach(r => assert(r.isLeft, r))
      assertEquals(after, 2)
      rs2.foreach(r => assert(r.isLeft, r))
      assertEquals(dfltFetched, 1)
    }
  }

  test("aud・iss の誤り・期限切れ（ずれは 60 秒まで許す）は断る") {
    for {
      (aud, _) <- verify(FakeIdp.sign(claims(now, aud = "other".asJson)))
      (audArr, _) <- verify(FakeIdp.sign(claims(now, aud = List("other", "svc").asJson)))
      (iss, _) <-
        verify(FakeIdp.sign(claims(now).deepMerge(Json.obj("iss" -> "https://evil.example.com".asJson))))
      (expired, fetched) <- verify(FakeIdp.sign(claims(now, exp = now.getEpochSecond - 61)))
      (skew, _) <- verify(FakeIdp.sign(claims(now, exp = now.getEpochSecond - 30)))
    } yield {
      assertEquals(aud, Left("audience mismatch"))
      assert(audArr.isRight, audArr)
      assert(iss.isLeft, iss)
      assertEquals(expired, Left("token expired"))
      // 中身で断ったものは、鍵を取りに行かない
      assertEquals(fetched, 0)
      assert(skew.isRight, skew)
    }
  }

  test("typ の誤り・typ なしは断る") {
    for {
      (jwt, _) <- verify(FakeIdp.sign(claims(now), typ = "JWT"))
      (none, _) <- verify(FakeIdp.sign(claims(now), typ = ""))
    } yield {
      assertEquals(jwt, Left("unexpected typ: JWT"))
      assert(none.isLeft)
    }
  }

  test("知らないイベント・複数のイベント・知らない理由・理由なし・sub なしは断る") {
    val cases = List(
      claims(now, Json.obj("urn:sbirds:event:user-deleted" -> Json.obj())),
      claims(now, Json.obj()),
      claims(now, Json.obj(UserEvents.UpdatedEvent -> Json.obj()).deepMerge(FakeIdp.revokedEvent("disabled"))),
      claims(now, FakeIdp.revokedEvent("bored")),
      claims(now, Json.obj(UserEvents.RevokedEvent -> Json.obj())),
      claims(now, sub = "")
    )
    cases.traverse(c => verify(FakeIdp.sign(c)).map(_._1)).map { rs =>
      rs.foreach(r => assert(r.isLeft, r))
      assertEquals(rs.head, Left("unknown event: urn:sbirds:event:user-deleted"))
    }
  }

  test("理由の 4 つはどれも受け付ける") {
    UserEvents.Reasons.toList.traverse(r => verify(FakeIdp.sign(claims(now, FakeIdp.revokedEvent(r))))).map {
      rs => rs.foreach((r, _) => assert(r.isRight, r))
    }
  }

  test("dispatch: Updated は restored → updated、Revoked は revoked") {
    Ref.of[IO, List[String]](Nil).flatMap { log =>
      val h = new UserEventHandler {
        def revoked(sub: String, reason: String) = log.update(s"revoked $sub $reason" :: _)
        def restored(sub: String) = log.update(s"restored $sub" :: _)
        override def updated(sub: String, claims: Json) = log.update(s"updated $sub" :: _)
      }
      UserEventHandler.dispatch(h, UserEvent.Updated("a", Json.obj())) *>
        UserEventHandler.dispatch(h, UserEvent.Revoked("b", "deleted")) *>
        log.get.map(l => assertEquals(l.reverse, List("restored a", "updated a", "revoked b deleted")))
    }
  }
}

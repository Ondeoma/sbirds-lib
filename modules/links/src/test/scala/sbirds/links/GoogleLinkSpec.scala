package sbirds.links

import cats.effect.*
import io.circe.Json
import io.circe.syntax.*
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.client.Client
import org.http4s.dsl.io.*
import org.http4s.headers.Authorization
import org.http4s.implicits.*
import sbirds.auth.SecretBox

import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Google との連携（GoogleLink）を、偽の Google と DB を使わない保存先で確かめる. */
class GoogleLinkSpec extends CatsEffectSuite {

  private final class MemStore extends IntegrationTokenStore(null) {
    val states = new ConcurrentHashMap[String, (UUID, String, String, String)]()
    val tokens = new ConcurrentHashMap[(UUID, String), String]()
    override def saveState(s: String, u: UUID, p: String, v: String, r: String, e: Instant): IO[Unit] =
      IO(states.put(s, (u, p, v, r))).void
    override def takeState(s: String, p: String): IO[Option[(UUID, String, String)]] =
      IO(Option(states.remove(s)).filter(_._2 == p).map(x => (x._1, x._3, x._4)))
    override def saveToken(u: UUID, p: String, t: String): IO[Unit] = IO(tokens.put(u -> p, t)).void
    override def token(u: UUID, p: String): IO[Option[String]] = IO(Option(tokens.get(u -> p)))
    override def deleteToken(u: UUID, p: String): IO[Unit] = IO(tokens.remove(u -> p)).void
  }

  private val box = new SecretBox("k" * 40, "t:")
  private val cfg = GoogleConfig(
    "cid",
    "csec",
    GoogleLink.CalendarScope,
    "https://g.test/auth",
    "http://g.test/token",
    "http://g.test/revoke"
  )

  /** 偽の Google. refresh は refreshOk のときだけ通す. API は Bearer acc-N を受ける. 受けた要求を覚える. */
  private def google(seen: Ref[IO, List[String]], refreshOk: Ref[IO, Boolean], n: Ref[IO, Int]) =
    Client.fromHttpApp(HttpRoutes.of[IO] {
      case r @ POST -> Root / "token" =>
        r.as[UrlForm].flatMap { f =>
          val ok = f.getFirst("client_id").contains("cid") && f.getFirst("client_secret").contains("csec")
          f.getFirst("grant_type") match {
            case Some("authorization_code") if ok && f.getFirst("code").contains("good") =>
              seen.update(_ :+ "code") *> n.updateAndGet(_ + 1).flatMap(i =>
                Ok(Json.obj(
                  "access_token" -> s"acc-$i".asJson,
                  "refresh_token" -> "ref-1".asJson,
                  "expires_in" -> 3599.asJson
                ))
              )
            case Some("authorization_code") if ok && f.getFirst("code").contains("norefresh") =>
              Ok(Json.obj("access_token" -> "acc-x".asJson, "expires_in" -> 3599.asJson))
            case Some("refresh_token") if ok && f.getFirst("refresh_token").contains("ref-1") =>
              refreshOk.get.flatMap(good =>
                if good then
                  seen.update(_ :+ "refresh") *> n.updateAndGet(_ + 1).flatMap(i =>
                    Ok(Json.obj("access_token" -> s"acc-$i".asJson, "expires_in" -> 3599.asJson))
                  )
                else BadRequest(Json.obj("error" -> "invalid_grant".asJson))
              )
            case _ => BadRequest(Json.obj("error" -> "invalid_request".asJson))
          }
        }
      case r @ POST -> Root / "revoke" =>
        r.as[UrlForm].flatMap(f => seen.update(_ :+ s"revoke:${f.getFirst("token").getOrElse("")}") *> Ok())
      case r @ POST -> Root / "events" =>
        val auth = r.headers.get[Authorization].map(_.credentials.renderString).getOrElse("")
        seen.update(_ :+ s"api:$auth") *> Ok(Json.obj("id" -> "ev1".asJson))
      case _ => NotFound()
    }.orNotFound)

  private def setup = for {
    seen <- Ref.of[IO, List[String]](Nil)
    refreshOk <- Ref.of[IO, Boolean](true)
    n <- Ref.of[IO, Int](0)
    store = new MemStore
    link <- GoogleLink.create(cfg, google(seen, refreshOk, n), store, box)
  } yield (link, store, seen, refreshOk)

  private val me = UUID.randomUUID()
  private val events = Request[IO](Method.POST, uri"http://g.test/events")

  test("許可の画面の URL は offline・consent・PKCE を求め、sub は渡さない") {
    setup.flatMap { case (link, store, _, _) =>
      link.authorizeUrl(me, "https://svc.test/cb", "/todos", Some("sub-1")).map { u =>
        val q = Uri.unsafeFromString(u).query.params
        assert(u.startsWith("https://g.test/auth?"))
        assertEquals(q.get("access_type"), Some("offline"))
        assertEquals(q.get("prompt"), Some("consent"))
        assertEquals(q.get("scope"), Some(GoogleLink.CalendarScope))
        assertEquals(q.get("code_challenge_method"), Some("S256"))
        assertEquals(q.get("login_hint"), None)
        assertEquals(store.states.size(), 1)
      }
    }
  }

  test("コードを替えると refresh token を暗号化して保存し、受け取ったアクセストークンで呼ぶ") {
    setup.flatMap { case (link, store, seen, _) =>
      for {
        r <- link.exchange(me, "good", "v", "https://svc.test/cb", None)
        res <- link.call(me, events)(_.as[Json])
        s <- seen.get
      } yield {
        assertEquals(r, LinkClient.Exchanged.Connected)
        assert(!store.tokens.get(me -> "google").contains("ref-1"))
        assertEquals(res.map(_.hcursor.get[String]("id").toOption), Right(Some("ev1")))
        // 覚えたアクセストークンを使うので refresh しない
        assertEquals(s, List("code", "api:Bearer acc-1"))
      }
    }
  }

  test("refresh token を返さなければ保存せず失効させる") {
    setup.flatMap { case (link, store, seen, _) =>
      link.exchange(me, "norefresh", "v", "https://svc.test/cb", None).flatMap(r =>
        seen.get.map { s =>
          assertEquals(r, LinkClient.Exchanged.Failed)
          assert(store.tokens.isEmpty)
          assertEquals(s, List("revoke:acc-x"))
        }
      )
    }
  }

  test("覚えていなければ refresh token で受け取り直す. 取り消されていたら保存を消して Expired") {
    setup.flatMap { case (_, store, seen, refreshOk) =>
      for {
        link2 <- GoogleLink.create(cfg, google(seen, refreshOk, Ref.unsafe[IO, Int](10)), store, box)
        _ <- IO(store.tokens.put(me -> "google", box.encrypt("ref-1", LinkClient.tokenContext(me, "google"))))
        ok <- link2.call(me, events)(_ => IO.unit)
        _ <- refreshOk.set(false)
        link3 <- GoogleLink.create(cfg, google(seen, refreshOk, Ref.unsafe[IO, Int](20)), store, box)
        ng <- link3.call(me, events)(_ => IO.unit)
      } yield {
        assertEquals(ok, Right(()))
        assertEquals(ng, Left(LinkFailure.Expired))
        assert(store.tokens.isEmpty)
      }
    }
  }

  test("連携をやめると refresh token を失効させて消す") {
    setup.flatMap { case (link, store, seen, _) =>
      for {
        _ <- link.exchange(me, "good", "v", "x", None)
        _ <- link.disconnect(me)
        s <- seen.get
        c <- link.call(me, events)(_ => IO.unit)
      } yield {
        assert(s.contains("revoke:ref-1"))
        assert(store.tokens.isEmpty)
        assertEquals(c, Left(LinkFailure.NotConnected))
      }
    }
  }
}

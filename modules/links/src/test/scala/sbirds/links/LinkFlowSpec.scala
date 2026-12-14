package sbirds.links

import cats.effect.*
import cats.syntax.all.*
import io.circe.Json
import io.circe.syntax.*
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.client.Client
import org.http4s.dsl.io.*
import org.http4s.headers.{Authorization, Location}
import org.http4s.implicits.*
import sbirds.auth.SecretBox
import sbirds.db.OutboxResult
import sbirds.net.NetGuard

import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 連携の入口（LinkRoutes）・リンク先の名前（LinkTitles）・stui への投稿（StuiClient）を、偽の stui と DB を使わない保存先で確かめる. */
class LinkFlowSpec extends CatsEffectSuite {

  /** DB を使わない保存先. */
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
  private val cfg = LinkConfig("stui", "https://chat.test", "http://stui.internal", "svc", "secret", "read write")

  /** 偽の stui（トークンの入口・失効・チャンネル・受信 Webhook・通知・名前の問い合わせ）. 受けた要求の本文を覚える. */
  private def stui(seen: Ref[IO, List[(String, Json)]], lookupStatus: Status = Status.Ok) = {
    def bearer(r: Request[IO]) = r.headers.get[Authorization].exists(_.credentials.renderString == "Bearer tok-1")
    Client.fromHttpApp(HttpRoutes.of[IO] {
      case r @ POST -> Root / "oauth" / "token" =>
        r.as[UrlForm].flatMap(f =>
          seen.update(_ :+ ("token" -> f.getFirst("code").asJson)) *>
            (if f.getFirst("code").contains("good") then Ok(Json.obj("access_token" -> "tok-1".asJson))
             else BadRequest(Json.obj("error" -> "invalid_grant".asJson)))
        )
      case POST -> Root / "oauth" / "revoke" => seen.update(_ :+ ("revoke" -> Json.Null)) *> Ok()
      case r @ GET -> Root / "api" / "channels" if bearer(r) =>
        Ok(Json.arr(
          Json.obj("id" -> "c2".asJson, "name" -> "b".asJson, "kind" -> "private".asJson, "role" -> "admin".asJson),
          Json.obj("id" -> "c1".asJson, "name" -> "A".asJson, "kind" -> "public".asJson),
          Json.obj("id" -> "c3".asJson, "name" -> "dm".asJson, "kind" -> "dm".asJson)
        ))
      case r @ POST -> Root / "api" / "hooks" / "incoming" if bearer(r) =>
        r.as[Json].flatMap(j =>
          seen.update(_ :+ ("hook" -> j)) *>
            Created(Json.obj("hook" -> Json.obj("id" -> "h1".asJson), "url" -> "https://chat.test/hooks/abc_1".asJson))
        )
      case r @ POST -> Root / "api" / "apps" / "notify" if bearer(r) =>
        r.as[Json].flatMap(j => seen.update(_ :+ ("notify" -> j)) *> Created(Json.obj()))
      case r @ POST -> Root / "api" / "pages" / "lookup" if bearer(r) =>
        r.as[Json].flatMap(j =>
          seen.update(_ :+ ("lookup" -> j)) *>
            Response[IO](lookupStatus).withEntity(Json.obj("pages" ->
              Json.arr(Json.obj("id" -> "p1".asJson, "title" -> "ページ".asJson))))
              .pure[IO]
        )
      case _ => IO.pure(Response[IO](Status.Unauthorized))
    }.orNotFound)
  }

  private def site(l: LinkClient, me: UUID, connected: Ref[IO, Int]) = new LinkSite {
    def publicUrl = "https://svc.test/"
    def link(p: String) = Option.when(p == "stui")(l)
    def withUser(req: Request[IO])(f: UUID => IO[Response[IO]]) = f(me)
    def notConfigured(p: String) = NotFound()
    def subOf(uid: UUID) = IO.pure(None)
    override def onConnected(uid: UUID, p: String) = connected.update(_ + 1)
  }

  private def location(r: Response[IO]): String = r.headers.get[Location].map(_.uri.renderString).getOrElse("")

  test("connect → callback で認可コードをトークンに替えて保存し、戻り先に結果を付ける. disconnect で失効させて消す") {
    val me = UUID.randomUUID()
    val store = new MemStore
    for {
      seen <- Ref.of[IO, List[(String, Json)]](Nil)
      n <- Ref.of[IO, Int](0)
      l = new LinkClient(cfg, stui(seen), store, box)
      routes = new LinkRoutes(site(l, me, n), Set("stui", "skiwi")).routes.orNotFound
      go <- routes.run(Request[IO](Method.GET, uri"/api/integrations/stui/connect?returnTo=/settings?tab=x"))
      auth = Uri.unsafeFromString(location(go))
      state = auth.query.params("state")
      bad <- routes.run(Request[IO](
        Method.GET,
        uri"/api/integrations/stui/callback".withQueryParams(Map("state" -> "nope"))
      ))
      ok <- routes.run(
        Request[IO](
          Method.GET,
          uri"/api/integrations/stui/callback".withQueryParams(Map("state" -> state, "code" -> "good"))
        )
      )
      tok <- l.token(me)
      count <- n.get
      unknown <- routes.run(Request[IO](Method.GET, uri"/api/integrations/skiwi/connect"))
      gone <- routes.run(Request[IO](Method.DELETE, uri"/api/integrations/stui/connection"))
      after <- l.token(me)
      calls <- seen.get
    } yield {
      assertEquals(go.status, Status.Found)
      assert(location(go).startsWith("https://chat.test/oauth/authorize?"), location(go))
      assertEquals(auth.query.params.get("redirect_uri"), Some("https://svc.test/api/integrations/stui/callback"))
      assertEquals(auth.query.params.get("scope"), Some("read write"))
      assertEquals(location(bad), "/settings?integration=stui&result=error")
      assertEquals(location(ok), "/settings?tab=x&integration=stui&result=connected")
      assertEquals(tok, Some("tok-1"))
      assertEquals(count, 1)
      assertEquals(unknown.status, Status.NotFound)
      assertEquals(gone.status, Status.NoContent)
      assertEquals(after, None)
      assertEquals(calls.map(_._1), List("token", "revoke"))
    }
  }

  test("callback: 拒否は denied、別の人が始めた連携・交換の失敗は error、外のサイトへは戻らない") {
    val me = UUID.randomUUID()
    val store = new MemStore
    for {
      seen <- Ref.of[IO, List[(String, Json)]](Nil)
      n <- Ref.of[IO, Int](0)
      l = new LinkClient(cfg, stui(seen), store, box)
      routes = new LinkRoutes(site(l, me, n), Set("stui")).routes.orNotFound
      _ <- store.saveState("s1", me, "stui", "v", "/back", Instant.now())
      _ <- store.saveState("s2", UUID.randomUUID(), "stui", "v", "/back", Instant.now())
      _ <- store.saveState("s3", me, "stui", "v", "https://evil.test/", Instant.now())
      _ <- store.saveState("s4", me, "stui", "v", "/back", Instant.now())
      cb = (q: Map[String, String]) =>
        routes.run(Request[IO](Method.GET, uri"/api/integrations/stui/callback".withQueryParams(q))).map(location)
      denied <- cb(Map("state" -> "s1", "error" -> "access_denied"))
      other <- cb(Map("state" -> "s2", "code" -> "good"))
      evil <- cb(Map("state" -> "s3", "code" -> "bad"))
      failed <- cb(Map("state" -> "s4", "code" -> "bad"))
      tok <- l.token(me)
    } yield {
      assertEquals(denied, "/back?integration=stui&result=denied")
      assertEquals(other, "/back?integration=stui&result=error")
      assertEquals(evil, "/settings?integration=stui&result=error")
      assertEquals(failed, "/back?integration=stui&result=error")
      assertEquals(tok, None)
    }
  }

  test("LinkTitles: まとめて引いて覚える. 2 回目は相手に問い合わせない. 連携していなければ NotConnected") {
    val me = UUID.randomUUID()
    val store = new MemStore
    val q = LinkTitles.Query[String, (String, String)](
      "/api/pages/lookup",
      "ids",
      "pages",
      j => (j.hcursor.get[String]("id").toOption, j.hcursor.get[String]("title").toOption).tupled,
      _._1
    )
    for {
      seen <- Ref.of[IO, List[(String, Json)]](Nil)
      l = new LinkClient(cfg, stui(seen), store, box)
      titles <- LinkTitles.create[String, (String, String)]
      none <- titles.lookup(l, me, List("p1"), q)
      _ <- store.saveToken(me, "stui", box.encrypt("tok-1", LinkClient.tokenContext(me, "stui")))
      first <- titles.lookup(l, me, List("p1", "p2"), q)
      second <- titles.lookup(l, me, List("p2", "p1"), q)
      calls <- seen.get
    } yield {
      assertEquals(none, Left(LinkFailure.NotConnected))
      assertEquals(first, Right(List("p1" -> "ページ")))
      assertEquals(second, Right(List("p1" -> "ページ")))
      assertEquals(calls, List("lookup" -> Json.obj("ids" -> List("p1", "p2").asJson)))
    }
  }

  test("StuiClient: チャンネル・受信 Webhook の作成（URL はサーバーから呼ぶ URL に付け替える）・通知・受信 Webhook への送信") {
    val me = UUID.randomUUID()
    val store = new MemStore
    for {
      seen <- Ref.of[IO, List[(String, Json)]](Nil)
      http = stui(seen)
      c = new StuiClient(new LinkClient(cfg, http, store, box))
      _ <- store.saveToken(me, "stui", box.encrypt("tok-1", LinkClient.tokenContext(me, "stui")))
      chs <- c.channels(me)
      hook <- c.createHook(me, "c1", "朝会", "svc")
      sent <- c.notify(me, StuiMessage("", "本文", ""), Some("c1"))
      nobody <- c.notify(UUID.randomUUID(), StuiMessage("t", "x", ""))
      calls <- seen.get
      posted <- Ref.of[IO, Option[Json]](None)
      hookHttp =
        Client.fromHttpApp(HttpApp[IO](r => r.as[Json].flatMap(j => posted.set(Some(j))).as(Response[IO](Status.Ok))))
      refused <- StuiClient.postHookText(
        Client[IO](_ => Resource.raiseError[IO, Response[IO], Throwable](NetGuard.Rejected.Internal("10.0.0.1"))),
        "http://10.0.0.1/hooks/abc",
        "x",
        "svc"
      )
      viaHook <- StuiClient.postHook(
        hookHttp,
        "http://stui.internal/hooks/abc_1",
        StuiMessage("見出し", "本文", ""),
        "svc",
        Some(":bell:")
      )
      body <- posted.get
    } yield {
      assertEquals(chs.map(_.map(c => c.id -> c.admin)), Right(List("c1" -> false, "c2" -> true)))
      assertEquals(hook, Right("h1" -> "http://stui.internal/hooks/abc_1"))
      assertEquals(
        calls.collectFirst { case ("hook", j) => j.hcursor.get[String]("name").toOption }.flatten,
        Some("svc: 朝会")
      )
      assertEquals(sent, (OutboxResult.Sent, Some(201)))
      assertEquals(
        calls.collectFirst { case ("notify", j) => j },
        Some(Json.obj("text" -> "本文".asJson, "channel" -> "c1".asJson))
      )
      assertEquals(nobody._1, OutboxResult.Skip("stui と連携していません"))
      assert(refused._1.isInstanceOf[OutboxResult.Skip], refused.toString)
      assertEquals(viaHook, (OutboxResult.Sent, Some(200)))
      assertEquals(
        body,
        Some(Json.obj("text" -> "**見出し**\n\n本文".asJson, "username" -> "svc".asJson, "icon_emoji" -> ":bell:".asJson))
      )
    }
  }
}

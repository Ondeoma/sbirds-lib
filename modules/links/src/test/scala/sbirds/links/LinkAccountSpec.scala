package sbirds.links

import cats.effect.*
import io.circe.Json
import io.circe.syntax.*
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.client.Client
import org.http4s.dsl.io.*
import org.http4s.headers.Location
import org.http4s.implicits.*
import sbirds.auth.{Crypto, SecretBox}
import sbirds.oauth.{OAuthClient, OAuthCode, OAuthCodes, OAuthProvider}

import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import scala.jdk.CollectionConverters.*

/**
 * 利用者の取り違えの確認: 同じブラウザで、連携する側（skea 役）には A、連携される側（stui 役. 本物の OAuthProvider）には B で
 * ログインしているとき、B のトークンを A の連携として保存しない.
 */
class LinkAccountSpec extends CatsEffectSuite {

  private val secret = "0123456789abcdef"
  private val cfg = LinkConfig("stui", "https://chat.test", "http://stui.internal", "skea", secret, "read")
  private val box = new SecretBox("k" * 40, "t:")
  private val callback = "https://skea.test/api/integrations/stui/callback"

  private val userA = UUID.randomUUID() // 連携する側（skea）の A
  private val stuiA = UUID.randomUUID() // 連携される側（stui）の A
  private val stuiB = UUID.randomUUID() // 連携される側（stui）の B

  /** DB を使わない保存先. */
  private final class MemStore extends IntegrationTokenStore(null) {
    val states = new ConcurrentHashMap[String, (UUID, String, String, String)]()
    val saved = new ConcurrentHashMap[(UUID, String), String]()
    override def saveState(s: String, u: UUID, p: String, v: String, r: String, e: Instant): IO[Unit] =
      IO(states.put(s, (u, p, v, r))).void
    override def takeState(s: String, p: String): IO[Option[(UUID, String, String)]] =
      IO(Option(states.remove(s)).filter(_._2 == p).map(x => (x._1, x._3, x._4)))
    override def saveToken(u: UUID, p: String, t: String): IO[Unit] = IO(saved.put(u -> p, t)).void
    override def token(u: UUID, p: String): IO[Option[String]] = IO(Option(saved.get(u -> p)))
    override def deleteToken(u: UUID, p: String): IO[Unit] = IO(saved.remove(u -> p)).void
    override def tokens(p: String): IO[List[(UUID, String)]] =
      IO(saved.asScala.toList.collect { case ((u, q), t) if q == p => (u, t) })
    override def deleteTokenIf(u: UUID, p: String, t: String): IO[Unit] = IO(saved.remove(u -> p, t)).void
  }

  /** 連携される側（stui 役）: 本物の OAuthProvider. Cookie の stui_session が a なら A、b なら B. */
  private final class Stui {
    val codes = new ConcurrentHashMap[String, OAuthCode]()
    val issued = new ConcurrentHashMap[String, UUID]()
    val revoked = new ConcurrentHashMap[String, Unit]()
    private val client = OAuthClient("skea", secret, callback, "skea", List("read"))
    private val host = new OAuthProvider.Host[UUID] {
      val settings = OAuthProvider.Settings("stui", cookieSecure = false)
      def client(id: String) = IO.pure(Option.when(id == "skea")(Stui.this.client))
      def browserSession(req: Request[IO]) =
        IO.pure(req.cookies.find(_.name == "stui_session").map(c => if c.content == "b" then stuiB else stuiA))
      def userId(s: UUID) = s
      def account(uid: UUID) = IO.pure(
        if uid == stuiA then Some(OAuthProvider.Account("Aさん", Some("sub-a")))
        else if uid == stuiB then Some(OAuthProvider.Account("Bさん", Some("sub-b")))
        else None
      )
      def tokenOwner(req: Request[IO], c: OAuthClient, token: String) =
        IO(Option(issued.get(token)).filterNot(_ => revoked.containsKey(token)))
      def consent(req: Request[IO], c: OAuthClient, s: UUID, scopes: List[String]) =
        IO.pure(OAuthProvider.Consent("連携", "<h1>連携</h1>"))
      val codes: OAuthCodes = new OAuthCodes {
        def createCode(hash: Array[Byte], c: OAuthCode, expires: Instant) =
          IO(Stui.this.codes.put(Crypto.hex(hash), c)).void
        def consumeCode(hash: Array[Byte]) = IO(Option(Stui.this.codes.remove(Crypto.hex(hash))))
      }
      def issue(req: Request[IO], c: OAuthClient, code: OAuthCode) = IO {
        val t = s"tok-${code.userId}"
        issued.put(t, code.userId)
        OAuthProvider.Token(t, code.scope)
      }
      def revoke(req: Request[IO], c: OAuthClient, token: String) = IO(revoked.put(token, ())).void
    }
    val app: HttpApp[IO] = new OAuthProvider(host).routes.orNotFound
    val http: Client[IO] = Client.fromHttpApp(app)
  }

  private def site(l: LinkClient) = new LinkSite {
    def publicUrl = "https://skea.test"
    def link(p: String) = Option.when(p == "stui")(l)
    def withUser(req: Request[IO])(f: UUID => IO[Response[IO]]) = f(userA)
    def notConfigured(p: String) = NotFound()
    def subOf(uid: UUID) = IO.pure(Option.when(uid == userA)("sub-a"))
  }

  private def location(r: Response[IO]): String = r.headers.get[Location].map(_.uri.renderString).getOrElse("")
  private def body(r: Response[IO]): IO[String] = r.as[String](using implicitly, EntityDecoder.text[IO])
  private def hidden(html: String, name: String): String =
    s"""name="$name" value="([^"]+)"""".r.findFirstMatchIn(html).map(_.group(1)).getOrElse("")

  /** 連携を始め、stui の許可の画面を stuiSession のブラウザで開いて許可し、skea の callback に戻ったときの結果. */
  private def flow(stui: Stui, store: MemStore, stuiSession: String): IO[(Response[IO], Option[Response[IO]])] = {
    val l = new LinkClient(cfg, stui.http, store, box)
    val skea = new LinkRoutes(site(l), _ == "stui").routes.orNotFound
    val cookie = RequestCookie("stui_session", stuiSession)
    for {
      go <- skea.run(Request[IO](Method.GET, uri"/api/integrations/stui/connect"))
      authorize = Uri.unsafeFromString(location(go))
      page <-
        stui.app.run(Request[IO](Method.GET, uri"/oauth/authorize".copy(query = authorize.query)).addCookie(cookie))
      html <- body(page)
      back <-
        if page.status != Status.Ok then IO.pure(None)
        else {
          val csrf = page.cookies.find(_.name == "stui_oauth_csrf").get
          val form = OAuthProvider.HiddenParams.flatMap(k => authorize.query.params.get(k).map(k -> _)) ++
            List("csrf" -> hidden(html, "csrf"), "decision" -> "allow")
          for {
            res <- stui.app.run(
              Request[IO](Method.POST, uri"/oauth/authorize").withEntity(UrlForm(form*)).addCookie(cookie)
                .addCookie(RequestCookie(csrf.name, csrf.content))
            )
            cb <- skea.run(Request[IO](Method.GET, Uri.unsafeFromString(location(res))))
          } yield Some(cb)
        }
    } yield (page, back)
  }

  test("連携を始めた利用者の sub を login_hint で渡す. 同じ人なら連携できる") {
    val stui = new Stui
    val store = new MemStore
    for {
      res <- flow(stui, store, "a")
      (page, back) = res
      html <- body(page)
      saved <- new LinkClient(cfg, stui.http, store, box).token(userA)
    } yield {
      assertEquals(page.status, Status.Ok)
      assert(html.contains("<b>Aさん</b> としてログインしています"), html)
      assertEquals(back.map(location), Some("/settings?integration=stui&result=connected"))
      assertEquals(saved, Some(s"tok-$stuiA"))
    }
  }

  test("stui に別の人（B）でログインしていれば、許可の画面を出さず、トークンも出さない") {
    val stui = new Stui
    val store = new MemStore
    for {
      res <- flow(stui, store, "b")
      (page, back) = res
      html <- body(page)
    } yield {
      assertEquals(page.status, Status.Forbidden)
      assert(html.contains("このサービスには別のアカウント（<b>Bさん</b>）でログインしています"), html)
      assert(html.contains("login_hint=sub-a"), html)
      assertEquals(back, None)
      assert(stui.codes.isEmpty && stui.issued.isEmpty)
      assert(store.saved.isEmpty)
    }
  }

  /** login_hint を見ない相手（トークンの応答の sub だけ返す. sub が None なら古い版で sub も返さない）. */
  private def oldProvider(sub: Option[String], revoked: Ref[IO, List[String]]): Client[IO] =
    Client.fromHttpApp(HttpRoutes.of[IO] {
      case POST -> Root / "oauth" / "token" =>
        Ok(Json.fromFields(List("access_token" -> "tok-x".asJson) ++ sub.map("sub" -> _.asJson)))
      case r @ POST -> Root / "oauth" / "revoke" =>
        r.as[UrlForm].flatMap(f => revoked.update(_ ++ f.getFirst("token"))) *> Ok()
    }.orNotFound)

  test("トークンの持ち主の sub が違えば、失効させて保存せず account_mismatch で戻す. sub を返さない古い版なら保存する") {
    def callback(sub: Option[String]) = for {
      revoked <- Ref.of[IO, List[String]](Nil)
      store = new MemStore
      l = new LinkClient(cfg, oldProvider(sub, revoked), store, box)
      skea = new LinkRoutes(site(l), _ == "stui").routes.orNotFound
      _ <- store.saveState("s1", userA, "stui", "v" * 43, "/settings", Instant.now().plusSeconds(60))
      r <- skea.run(Request[IO](
        Method.GET,
        uri"/api/integrations/stui/callback".withQueryParams(Map("state" -> "s1", "code" -> "c"))
      ))
      tok <- l.token(userA)
      rs <- revoked.get
    } yield (location(r), tok, rs)
    for {
      other <- callback(Some("sub-b"))
      same <- callback(Some("sub-a"))
      old <- callback(None)
    } yield {
      assertEquals(other, ("/settings?integration=stui&result=account_mismatch", None, List("tok-x")))
      assertEquals(same, ("/settings?integration=stui&result=connected", Some("tok-x"), Nil))
      assertEquals(old, ("/settings?integration=stui&result=connected", Some("tok-x"), Nil))
    }
  }

  test("片付け: 保存済みのトークンの持ち主を問い合わせ、連携を始めた利用者と違うものを失効させて消す") {
    val stui = new Stui
    val store = new MemStore
    val userC = UUID.randomUUID() // sub の分からない利用者（確かめない）
    val subs = Map(userA -> "sub-a", userC -> "sub-c")
    val l = new LinkClient(cfg, stui.http, store, box)
    def put(u: UUID, t: String) = store.saveToken(u, "stui", box.encrypt(t, LinkClient.tokenContext(u, "stui")))
    stui.issued.put(s"tok-$stuiB", stuiB)
    stui.issued.put(s"tok-$stuiA", stuiA)
    for {
      _ <- put(userA, s"tok-$stuiB")
      first <- LinkAccountCheck.once(List(l), u => IO.pure(subs.get(u)))
      gone <- l.token(userA)
      _ <- put(userA, s"tok-$stuiA")
      _ <- put(userC, s"tok-$stuiB")
      second <- LinkAccountCheck.once(List(l), u => IO.pure(if u == userA then Some("sub-a") else None))
      kept <- l.token(userA)
      keptC <- l.token(userC)
    } yield {
      assertEquals(first, 1)
      assertEquals(gone, None)
      assert(stui.revoked.containsKey(s"tok-$stuiB"))
      assertEquals(second, 0)
      assertEquals(kept, Some(s"tok-$stuiA"))
      assertEquals(keptC, Some(s"tok-$stuiB"))
    }
  }

  test("片付け: 相手が古い版で入口が無い・届かないときは何も消さない") {
    val store = new MemStore
    val missing = Client.fromHttpApp(HttpRoutes.of[IO] { case _ => NotFound() }.orNotFound)
    val down = Client[IO](_ => Resource.eval(IO.raiseError(new java.net.ConnectException("down"))))
    def put(u: UUID, t: String) = store.saveToken(u, "stui", box.encrypt(t, LinkClient.tokenContext(u, "stui")))
    for {
      _ <- put(userA, "tok-old")
      a <- LinkAccountCheck.once(List(new LinkClient(cfg, missing, store, box)), _ => IO.pure(Some("sub-a")))
      b <- LinkAccountCheck.once(List(new LinkClient(cfg, down, store, box)), _ => IO.pure(Some("sub-a")))
      kept <- new LinkClient(cfg, missing, store, box).token(userA)
    } yield {
      assertEquals((a, b), (0, 0))
      assertEquals(kept, Some("tok-old"))
    }
  }
}

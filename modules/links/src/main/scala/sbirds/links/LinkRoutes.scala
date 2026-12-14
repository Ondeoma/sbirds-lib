package sbirds.links

import cats.effect.*
import org.http4s.*
import org.http4s.dsl.Http4sDsl
import sbirds.http.HttpParts
import sbirds.shared.SafePath

import java.util.UUID

/**
 * 連携の入口でサービスごとに違う所（扱う連携先・画面の戻り先・ログインの確かめ方・連携した後にすること）.
 * 連携の始まり（connect）と戻り（callback）は画面からの移動（GET）なので、withUser は Cookie のセッションだけで受ける
 * （API トークンに、持ち主の連携を使わせない）.
 */
trait LinkSite {

  /** このサービスの公開 URL（相手に登録する戻りの URL は {publicUrl}/api/integrations/{連携先}/callback）. */
  def publicUrl: String

  /** 連携先の LinkClient（設定されていなければ None）. */
  def link(provider: String): Option[LinkClient]

  /** 画面のセッションの利用者だけ f を呼ぶ（そうでなければサービスのエラーの応答）. */
  def withUser(req: Request[IO])(f: UUID => IO[Response[IO]]): IO[Response[IO]]

  /** 連携が設定されていないときの応答. */
  def notConfigured(provider: String): IO[Response[IO]]

  /** 戻り先が無い・使えないときの画面. */
  def defaultBack: String = "/settings"

  /** 連携の後に戻る画面（connect の returnTo. 戻るときに allowBack で確かめる）. */
  def returnTo(req: Request[IO]): String = HttpParts.param(req, "returnTo").getOrElse(defaultBack)

  /** 戻ってよい先か（既定は同じサイトのパスだけ）. */
  def allowBack(to: String): Boolean = SafePath.isLocal(to)

  /** state が無い・期限切れのときの result. */
  def expiredResult: String = "error"

  /** 連携した・やめた後にすること（キャッシュを捨てる・監査ログなど）. */
  def onConnected(uid: UUID, provider: String): IO[Unit] = IO.unit

  def onDisconnected(uid: UUID, provider: String): IO[Unit] = IO.unit
}

/**
 * 兄弟のサービスとの OAuth 連携（認可コード + PKCE）の入口. known は受ける連携先（設定されていなくてもパスは受け、notConfigured を返す）.
 * 結果は戻り先に integration={連携先}&result={connected・denied・error など} を付けて返す.
 */
final class LinkRoutes(site: LinkSite, known: String => Boolean) extends Http4sDsl[IO] {

  val routes: HttpRoutes[IO] = HttpRoutes.of[IO] {
    case req @ GET -> Root / "api" / "integrations" / p / "connect" if known(p) => getConnect(req, p)
    case req @ GET -> Root / "api" / "integrations" / p / "callback" if known(p) => getCallback(req, p)
    case req @ DELETE -> Root / "api" / "integrations" / p / "connection" if known(p) => deleteConnection(req, p)
  }

  /** 連携を始める（相手の許可の画面へ）. */
  private def getConnect(req: Request[IO], p: String): IO[Response[IO]] =
    site.withUser(req)(uid =>
      withLink(p)(l => l.authorizeUrl(uid, LinkRoutes.callbackUrl(site.publicUrl, p), site.returnTo(req)).map(found))
    )

  /** 許可の画面から戻ったとき: コードをトークンに替えて保存する. */
  private def getCallback(req: Request[IO], p: String): IO[Response[IO]] =
    site.withUser(req)(uid =>
      withLink(p) { l =>
        def param(k: String) = HttpParts.param(req, k)
        param("state").fold(IO.pure(None))(l.takeState).flatMap {
          case None => done(p, site.defaultBack, site.expiredResult)
          // 別の人が始めた連携の戻りは受けない（state を盗まれたとき、他人のトークンを自分に結び付けさせない）
          case Some((owner, _, back)) if owner != uid => done(p, back, "error")
          case Some((_, _, back)) if param("error").isDefined =>
            done(p, back, if (param("error").contains("access_denied")) "denied" else "error")
          case Some((_, verifier, back)) =>
            param("code").fold(done(p, back, "error"))(code =>
              l.exchange(uid, code, verifier, LinkRoutes.callbackUrl(site.publicUrl, p)).flatMap {
                case true => site.onConnected(uid, p) *> done(p, back, "connected")
                case false => done(p, back, "error")
              }
            )
        }
      }
    )

  /** 連携をやめる（相手のトークンも失効させる）. */
  private def deleteConnection(req: Request[IO], p: String): IO[Response[IO]] =
    site.withUser(req)(uid => withLink(p)(l => l.disconnect(uid) *> site.onDisconnected(uid, p) *> NoContent()))

  private def withLink(p: String)(f: LinkClient => IO[Response[IO]]): IO[Response[IO]] =
    site.link(p).fold(site.notConfigured(p))(f)

  private def found(to: String): Response[IO] = HttpParts.redirect(to, noStore = true, lenient = true)

  private def done(p: String, returnTo: String, result: String): IO[Response[IO]] =
    IO.pure(found(LinkRoutes.withResult(
      Option(returnTo).filter(site.allowBack).getOrElse(site.defaultBack),
      p,
      result
    )))
}

object LinkRoutes {

  def callbackUrl(publicUrl: String, provider: String): String =
    s"${publicUrl.stripSuffix("/")}/api/integrations/$provider/callback"

  /** 戻り先に integration=…&result=… を付ける. */
  def withResult(back: String, provider: String, result: String): String =
    back + (if (back.contains("?")) "&" else "?") + s"integration=$provider&result=$result"
}

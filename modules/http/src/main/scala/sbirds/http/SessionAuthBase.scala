package sbirds.http

import cats.effect.IO
import cats.syntax.all.*
import org.http4s.*
import org.typelevel.ci.CIString
import sbirds.auth.Crypto

import java.time.Instant

/** SessionAuthBase が使う DB の操作（各サービスの UserStore を包む. どれもトークンの SHA-256 のハッシュで引く）. */
trait SessionBackend[P] {

  /** API キー（Bearer. 形は確かめた後）の持ち主. req は MCP の印などを見るため. */
  protected def findKey(hash: Array[Byte], req: Request[IO], now: Instant): IO[Option[P]]

  /** 期限内の画面のセッションの持ち主. */
  protected def findSession(hash: Array[Byte], now: Instant): IO[Option[P]]

  /** セッションに持った項目（`AppNames.fromStored` で読む）. */
  protected def sessionClaims(hash: Array[Byte]): IO[Option[String]]

  protected def deleteSession(hash: Array[Byte]): IO[Unit]
}

/**
 * 各サービスの SessionAuth の骨組み: Bearer の API キーなら findKey、無ければ Cookie のセッションで findSession.
 * セッションの発行（issue）は、保存する列がサービスごとに違うので、`cookie` を使ってサービスで書く.
 * {{{
 * final class SessionAuth(users: UserStore, cfg: ApiConfig)
 *     extends SessionAuthBase[Principal](new SessionCookie(cfg.cookieName, cfg.cookieSecure, cfg.sessionTtl), ApiKeys.looksLike) {
 *   protected def findKey(hash: Array[Byte], req: Request[IO], now: Instant) = users.findToken(hash, now).map(…)
 *   protected def findSession(hash: Array[Byte], now: Instant) = users.findSession(hash, now).map(…)
 *   protected def sessionClaims(hash: Array[Byte]) = users.sessionClaims(hash)
 *   protected def deleteSession(hash: Array[Byte]) = users.deleteSession(hash)
 *   def issue(user: User, claims: Option[String]) = cookie.issue((h, exp) => users.createSession(h, user.id, exp, claims))
 * }
 * }}}
 *
 * @param looksLike    API キーの形か（接頭辞など）
 * @param strictBearer 真なら、形の違う Bearer も bearer として扱い、Cookie を見ずに断る（偽なら、形の違う Bearer は無いものとして Cookie を見る）
 */
abstract class SessionAuthBase[P](protected val cookie: SessionCookie,
                                  looksLike: String => Boolean,
                                  strictBearer: Boolean = false)
  extends SessionBackend[P] {

  /** Bearer の値（strictBearer でなければ API キーの形のものだけ）. */
  def bearer(req: Request[IO]): Option[String] = {
    val b = HttpParts.bearer(req).map(_.trim)
    if strictBearer then b else b.filter(looksLike)
  }

  /** 要求の API キー（Bearer 以外の渡し方も受けるときは上書きする）. */
  protected def keyOf(req: Request[IO]): Option[String] = bearer(req)

  /**
   * IdP（sruru）が MCP 用に出したアクセストークン（JWT）を確かめるもの. 渡すと、Bearer が JWT の形のときに確かめて findOAuth で持ち主を引く
   * （Claude Code などが OAuth で MCP を使うとき. MCP のツールが REST を呼ぶときも同じトークンが来る）. None なら JWT は受け付けない.
   */
  protected def mcpTokens: Option[sbirds.auth.McpAccessTokens] = None

  /** MCP 用のアクセストークンの持ち主（IdP の sub で利用者を引く. 書けるかは grant.canWrite）. 居ない・止めた利用者なら None. */
  protected def findOAuth(grant: sbirds.auth.McpGrant, req: Request[IO]): IO[Option[P]] = IO.pure(None)

  /** 誰の要求か（ログインしていない・キーやセッションが正しくなければ None）. */
  def fromRequest(req: Request[IO]): IO[Option[P]] =
    (mcpTokens, HttpParts.bearer(req).map(_.trim).filter(sbirds.auth.McpAccessTokens.looksLike)) match {
      case (Some(v), Some(jwt)) =>
        v.verify(jwt, Instant.now()).flatMap(_.flatTraverse(findOAuth(_, req)))
      case _ => fromKeyOrCookie(req)
    }

  private def fromKeyOrCookie(req: Request[IO]): IO[Option[P]] =
    keyOf(req) match {
      case Some(t) if looksLike(t) => findKey(Crypto.sha256(t), req, Instant.now())
      case Some(_) => IO.pure(None)
      case None =>
        cookie.token(req).filter(_.nonEmpty) match {
          case None => IO.pure(None)
          case Some(token) => findSession(Crypto.sha256(token), Instant.now())
        }
    }

  /** sbirds のアプリの表示名（ログインしたときにセッションに持った項目にある. API キーや開発用のログインでは空）. */
  def appNames(req: Request[IO]): IO[Map[String, String]] =
    if keyOf(req).isDefined then IO.pure(Map.empty) else cookie.appNames(req)(sessionClaims)

  /** 要求の Cookie のセッションを消す（ログインし直したとき. 新しいセッションの Cookie で上書きする前に呼ぶ）. */
  def drop(req: Request[IO]): IO[Unit] = cookie.drop(req)(deleteSession)

  /** セッションを消し、Cookie を消す指示を返す. */
  def revoke(req: Request[IO]): IO[ResponseCookie] = cookie.revoke(req)(deleteSession)
}

object SessionAuthBase {

  /** MCP からの呼び出しか（/mcp のパスか、MCP の中継が付ける見出し header があるか）. */
  def mcp(req: Request[IO], header: String): Boolean =
    req.pathInfo.renderString.startsWith("/mcp") || req.headers.get(CIString(header)).isDefined
}

package sbirds.auth

import cats.effect.IO
import cats.syntax.all.*
import io.circe.Json

import java.time.Instant

/**
 * MCP のアクセストークン（IdP〈sruru〉が resource〈RFC 8707〉を指定されて出した JWT. RFC 9068）を確かめた結果.
 *
 * @param sub      利用者の IdP の sub（このサービスが OIDC のログインで受け取るものと同じ決まりで作られている）
 * @param clientId トークンを受け取ったクライアント（Claude Code など）
 * @param scopes   許されたスコープ（「スラッグ:read」「スラッグ:write」）
 */
final case class McpGrant(sub: String, clientId: String, scopes: List[String]) {

  /** 書き込みを許されたか（「…:write」がある）. */
  def canWrite: Boolean = scopes.exists(_.endsWith(":write"))
}

/**
 * IdP が出した MCP 用のアクセストークンを確かめる. 確かめること:
 *  - 見出しの typ が at+jwt・署名が IdP の鍵（JWKS）で合う（HS 系・none は通さない. ID トークンの鍵の取り直しも OidcClient に任せる）
 *  - iss が IdP・aud がこのサービスの MCP のリソースの URL（resource）
 *  - exp が過ぎていない・nbf より後（時計のずれは skewSeconds まで）
 *  - スコープに「…:read」か「…:write」がある（aud で結び付いているので、スラッグはこのサービスのもの）
 * 合わなければ None（理由はログに出さない. 送り手に手がかりを与えない）. IdP に届かないときも None（401 になり、Claude Code は取り直す）.
 *
 * @param issuer         IdP の issuer
 * @param resource       このサービスの MCP のリソースの URL（例: https://skea.example.com/mcp. 末尾の / は比べない）
 * @param checkSignature 署名を IdP の鍵で確かめる（ふつうは OidcClient.checkSignature. 鍵の入れ替えのときの取り直しもそちらに任せる）
 */
final class McpAccessTokens(issuer: String,
                            resource: String,
                            checkSignature: String => IO[Either[String, Unit]],
                            skewSeconds: Long = 60) {

  /** ログインに使っている OidcClient の鍵で確かめる. */
  def this(oidc: OidcClient, resource: String) = this(oidc.config.issuer, resource, oidc.checkSignature)

  private val Resource = McpAccessTokens.normalize(resource)

  def verify(jwt: String, now: Instant): IO[Option[McpGrant]] =
    if !McpAccessTokens.looksLike(jwt) then IO.pure(None)
    else
      (Jose.header(jwt), Jose.claims(jwt)).tupled.toOption.filter((h, _) => headerOk(h)) match {
        case None => IO.pure(None)
        case Some((_, cl)) =>
          McpAccessTokens.grant(cl, issuer, Resource, now, skewSeconds) match {
            case None => IO.pure(None)
            case Some(g) => checkSignature(jwt).attempt.map(_.toOption.flatMap(_.toOption).as(g))
          }
      }

  private def headerOk(h: Json): Boolean = {
    val c = h.hcursor
    val alg = c.get[String]("alg").getOrElse("none")
    c.get[String]("typ").toOption.exists(_.equalsIgnoreCase("at+jwt")) && alg != "none" && !alg.startsWith("HS")
  }
}

object McpAccessTokens {

  /** JWT の形か（3 つの部分. API キーと見分ける）. */
  def looksLike(s: String): Boolean = s.startsWith("eyJ") && s.count(_ == '.') == 2

  /** 比べるときの形（末尾の / を除く）. */
  def normalize(url: String): String = url.trim.stripSuffix("/")

  /** 本体（署名の前に確かめられるもの）. 合えば McpGrant. */
  def grant(cl: Json, issuer: String, resource: String, now: Instant, skewSeconds: Long): Option[McpGrant] = {
    val c = cl.hcursor
    val aud = c.get[String]("aud").map(List(_)).orElse(c.get[List[String]]("aud")).getOrElse(Nil)
    val scopes = c.get[String]("scope").toOption.toList.flatMap(_.split(' ').filter(_.nonEmpty))
    val t = now.getEpochSecond
    for {
      iss <- c.get[String]("iss").toOption if normalize(iss) == normalize(issuer)
      if aud.map(normalize).contains(normalize(resource))
      exp <- c.get[Long]("exp").toOption if exp + skewSeconds > t
      if c.get[Long]("nbf").toOption.forall(_ - skewSeconds <= t)
      sub <- c.get[String]("sub").toOption.filter(_.nonEmpty)
      if scopes.exists(s => s.endsWith(":read") || s.endsWith(":write"))
    } yield McpGrant(sub, c.get[String]("client_id").getOrElse(""), scopes)
  }
}

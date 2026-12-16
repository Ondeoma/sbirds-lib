package sbirds.auth

import cats.effect.IO
import cats.syntax.all.*
import io.circe.Json
import io.circe.syntax.*
import munit.CatsEffectSuite

import java.time.Instant

/** MCP のアクセストークン（IdP が resource を指定されて出した at+jwt）の確かめ. */
class McpAccessTokensSpec extends CatsEffectSuite {

  private val Iss = "https://auth.example.test"
  private val Res = "https://svc.example.test/mcp"
  private val now = Instant.parse("2026-12-16T00:00:00Z")
  private val key = Jose.generate(JwsAlg.RS256)
  private val other = Jose.generate(JwsAlg.RS256)

  private val tokens =
    new McpAccessTokens(Iss, Res + "/", jwt => IO.pure(Jose.verifyWith(jwt, key.getPublic).void))

  private def claims(edit: Json => Json = identity): Json = edit(Json.obj(
    "iss" -> Iss.asJson,
    "sub" -> "taro".asJson,
    "aud" -> Res.asJson,
    "client_id" -> "claude-code".asJson,
    "scope" -> "svc:read".asJson,
    "exp" -> (now.getEpochSecond + 600).asJson,
    "iat" -> now.getEpochSecond.asJson
  ))

  private def jwt(cl: Json, typ: String = "at+jwt", k: java.security.KeyPair = key): String =
    Jose.sign(JwsAlg.RS256, "k1", k.getPrivate, cl, typ)

  test("合うトークン: sub・クライアント・スコープ. 書けるのは :write があるときだけ") {
    for {
      r <- tokens.verify(jwt(claims()), now)
      w <- tokens.verify(jwt(claims(_.deepMerge(Json.obj("scope" -> "svc:read svc:write".asJson)))), now)
      arr <- tokens.verify(jwt(claims(_.deepMerge(Json.obj("aud" -> List("x", Res).asJson)))), now)
    } yield {
      assertEquals(r, Some(McpGrant("taro", "claude-code", List("svc:read"))))
      assert(!r.get.canWrite)
      assert(w.exists(_.canWrite))
      assert(arr.isDefined)
    }
  }

  test("aud・iss・期限・スコープ・typ・署名・形が合わなければ通さない") {
    val bad = List(
      jwt(claims(_.deepMerge(Json.obj("aud" -> "https://other.example.test/mcp".asJson)))),
      jwt(claims(_.deepMerge(Json.obj("iss" -> "https://evil.example.test".asJson)))),
      jwt(claims(_.deepMerge(Json.obj("exp" -> (now.getEpochSecond - 120).asJson)))),
      jwt(claims(_.deepMerge(Json.obj("nbf" -> (now.getEpochSecond + 600).asJson)))),
      jwt(claims(_.deepMerge(Json.obj("scope" -> "openid profile".asJson)))),
      jwt(claims(), typ = "JWT"),
      jwt(claims(), k = other),
      "svc_abcdefg"
    )
    bad.traverse(tokens.verify(_, now)).map(rs => assertEquals(rs, List.fill(bad.size)(None)))
  }

  test("HS 系・none の見出しは、署名を確かめる前に断る") {
    def unsigned(alg: String): String = {
      val enc = java.util.Base64.getUrlEncoder.withoutPadding
      val h = enc.encodeToString(Json.obj("alg" -> alg.asJson, "typ" -> "at+jwt".asJson).noSpaces.getBytes)
      val p = enc.encodeToString(claims().noSpaces.getBytes)
      s"$h.$p.sig"
    }
    var called = 0
    val t = new McpAccessTokens(Iss, Res, _ => IO { called += 1; Right(()) })
    List("HS256", "none").traverse(a => t.verify(unsigned(a), now)).map { rs =>
      assertEquals(rs, List(None, None))
      assertEquals(called, 0)
    }
  }

  test("IdP に届かない（署名を確かめられない）ときは通さない") {
    val t = new McpAccessTokens(Iss, Res, _ => IO.raiseError(new RuntimeException("down")))
    t.verify(jwt(claims()), now).map(assertEquals(_, None))
  }
}

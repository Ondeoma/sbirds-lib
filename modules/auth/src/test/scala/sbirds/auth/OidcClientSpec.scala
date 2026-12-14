package sbirds.auth

import cats.effect.*
import cats.effect.unsafe.implicits.global
import io.circe.Json
import io.circe.syntax.*
import org.http4s.*
import org.http4s.circe.*
import org.http4s.client.Client

import java.nio.charset.StandardCharsets
import java.security.{KeyPairGenerator, Signature}
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import scala.concurrent.duration.*

class OidcClientSpec extends munit.FunSuite {

  private val enc = Base64.getUrlEncoder.withoutPadding()
  private def b64(b: Array[Byte]) = enc.encodeToString(b)
  private def unsigned(n: java.math.BigInteger) = {
    val b = n.toByteArray; if b.length > 1 && b(0) == 0 then b.drop(1) else b
  }

  private val issuer = "https://idp.example.com"
  private val cfg = OidcConfig(issuer, "skakapo", "client-secret-0123456789", "https://cal.example.com/auth/callback")

  private val rsa = { val g = KeyPairGenerator.getInstance("RSA"); g.initialize(2048); g.generateKeyPair() }
  private val jwk = {
    val p = rsa.getPublic.asInstanceOf[RSAPublicKey]
    Json.obj(
      "kty" -> "RSA".asJson,
      "kid" -> "r1".asJson,
      "use" -> "sig".asJson,
      "n" -> b64(unsigned(p.getModulus)).asJson,
      "e" -> b64(unsigned(p.getPublicExponent)).asJson
    )
  }
  private val token = {
    val input = b64(Json.obj("alg" -> "RS256".asJson, "kid" -> "r1".asJson).noSpaces.getBytes(StandardCharsets.UTF_8)) +
      "." + b64(Json.obj("sub" -> "u1".asJson).noSpaces.getBytes(StandardCharsets.UTF_8))
    val s = Signature.getInstance("SHA256withRSA"); s.initSign(rsa.getPrivate);
    s.update(input.getBytes(StandardCharsets.US_ASCII))
    input + "." + b64(s.sign())
  }

  /** discovery の id_token_signing_alg_values_supported を差し替えられる IdP. discovery を返した回数を数える. */
  private final class FakeIdp(initial: List[String]) {
    val algs = new AtomicReference(initial)
    val discoveries = new AtomicInteger(0)
    val client: Client[IO] = Client.fromHttpApp(HttpApp[IO] { req =>
      req.uri.path.renderString match {
        case "/.well-known/openid-configuration" =>
          IO(discoveries.incrementAndGet()) *> IO.pure(
            Response[IO](Status.Ok).withEntity(
              Json.obj(
                "issuer" -> issuer.asJson,
                "authorization_endpoint" -> s"$issuer/oauth2/authorize".asJson,
                "token_endpoint" -> s"$issuer/oauth2/token".asJson,
                "jwks_uri" -> s"$issuer/oauth2/jwks".asJson,
                "id_token_signing_alg_values_supported" -> algs.get.asJson
              )
            )
          )
        case "/oauth2/jwks" => IO.pure(Response[IO](Status.Ok).withEntity(Json.obj("keys" -> List(jwk).asJson)))
        case _ => IO.pure(Response[IO](Status.NotFound))
      }
    })
  }

  test("IdP が新しい署名の方式を出し始めたら、discovery を取り直して受け入れる（再起動しなくてよい）") {
    val idp = FakeIdp(List("ES256"))
    val oc = OidcClient.create(cfg, idp.client, minRefetch = Duration.Zero).unsafeRunSync()
    assert(oc.checkSignature(token).unsafeRunSync().isLeft, "許していない方式は拒む")
    idp.algs.set(List("ES256", "RS256"))
    assertEquals(oc.checkSignature(token).unsafeRunSync(), Right(()))
    // 取り直した設定を覚えているので、次からは取り直さない
    val n = idp.discoveries.get
    assertEquals(oc.checkSignature(token).unsafeRunSync(), Right(()))
    assertEquals(idp.discoveries.get, n)
  }

  test("取り直しは minRefetch に 1 回まで（合わない JWT が続いても IdP に取らせ続けない）") {
    val idp = FakeIdp(List("ES256"))
    val oc = OidcClient.create(cfg, idp.client, minRefetch = 1.hour).unsafeRunSync()
    (1 to 5).foreach(_ => assert(oc.checkSignature(token).unsafeRunSync().isLeft))
    assertEquals(idp.discoveries.get, 1)
    idp.algs.set(List("RS256"))
    assert(oc.checkSignature(token).unsafeRunSync().isLeft, "間隔の内は手元の設定のまま")
    assertEquals(idp.discoveries.get, 1)
  }
}

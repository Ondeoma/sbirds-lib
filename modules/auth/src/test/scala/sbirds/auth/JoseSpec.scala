package sbirds.auth

import cats.effect.*
import io.circe.Json
import io.circe.syntax.*
import munit.CatsEffectSuite
import sbirds.devidp.FakeIdp

import java.time.Instant

class JoseSpec extends CatsEffectSuite {
  private val claims = Json.obj("sub" -> "u1".asJson, "aud" -> "svc".asJson)

  test("一覧のすべての方式で、署名・JWK の書き出しと読み込み・検証が往復する. 改ざんは断る") {
    JwsAlg.values.foreach { alg =>
      val kp = Jose.generate(alg)
      val jwk = Jose.publicJwk("k1", alg, kp.getPublic)
      assertEquals(jwk.hcursor.get[String]("kty").toOption, Some(alg.kty), alg.name)
      assertEquals(jwk.hcursor.get[String]("alg").toOption, Some(alg.name), alg.name)
      // JWK から読んだ鍵は元の鍵と同じ
      assertEquals(Jose.publicKey(jwk).map(_.getEncoded.toSeq), Right(kp.getPublic.getEncoded.toSeq), alg.name)
      val jwt = Jose.sign(alg, "k1", kp.getPrivate, claims)
      assertEquals(Jose.verify(jwt, List(jwk)), Right(claims), alg.name)
      val Array(h, _, s) = jwt.split('.')
      val forged = s"$h.${java.util.Base64.getUrlEncoder.withoutPadding.encodeToString("""{"sub":"u2"}""".getBytes)}.$s"
      assert(Jose.verify(forged, List(jwk)).isLeft, alg.name)
      // 秘密鍵は保存した形から戻せる
      val back = Jose.decodePrivate(alg, Jose.encodePrivate(kp.getPrivate))
      assertEquals(Jose.verify(Jose.sign(alg, "k1", back, claims), List(jwk)), Right(claims), alg.name)
    }
  }

  test("ML-DSA-65 の大きさ（公開鍵 1952 B・署名 3309 B）と、パラメータの取り違えを断る") {
    val kp = Jose.generate(JwsAlg.MlDsa65)
    val jwk = Jose.publicJwk("k1", JwsAlg.MlDsa65, kp.getPublic)
    assertEquals(java.util.Base64.getUrlDecoder.decode(jwk.hcursor.get[String]("pub").toOption.get).length, 1952)
    val jwt = Jose.sign(JwsAlg.MlDsa65, "k1", kp.getPrivate, claims)
    assertEquals(java.util.Base64.getUrlDecoder.decode(jwt.split('.')(2)).length, 3309)
    // 鍵は ML-DSA-65 なのに、JWK・header を ML-DSA-44 と偽る
    intercept[IllegalArgumentException](Jose.publicJwk("k1", JwsAlg.MlDsa44, kp.getPublic))
    val lying = jwk.mapObject(_.add("alg", "ML-DSA-44".asJson))
    assert(Jose.publicKey(lying).isLeft)
    // AKP の JWK は alg が必須
    assert(Jose.publicKey(jwk.mapObject(_.remove("alg"))).isLeft)
  }

  test("方式・鍵の選び方: JWK の alg と header の alg の不一致・kid の不一致・none・一覧に無い方式・allowed の外は断る") {
    val rsa = Jose.generate(JwsAlg.RS256)
    val ec = Jose.generate(JwsAlg.ES256)
    val rsaJwk = Jose.publicJwk("r1", JwsAlg.RS256, rsa.getPublic)
    val jwt = Jose.sign(JwsAlg.RS256, "r1", rsa.getPrivate, claims)
    // 同じ RSA の鍵でも、JWK の alg が RS512 なら RS256 の JWT には使わない
    assert(Jose.verify(jwt, List(rsaJwk.mapObject(_.add("alg", "RS512".asJson)))).isLeft)
    assert(Jose.verify(Jose.sign(JwsAlg.RS256, "other", rsa.getPrivate, claims), List(rsaJwk)).isLeft)
    // kid の無い JWK は候補にする（登録した証明書の鍵など）
    assertEquals(Jose.verify(jwt, List(rsaJwk.mapObject(_.remove("kid")))), Right(claims))
    val h = (s: String) => java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(s.getBytes)
    val body = jwt.split('.')(1)
    assert(Jose.verify(s"${h("""{"alg":"none"}""")}.$body.", List(rsaJwk)).isLeft)
    assert(Jose.verify(s"${h("""{"alg":"PS256","kid":"r1"}""")}.$body.${jwt.split('.')(2)}", List(rsaJwk)).isLeft)
    assert(Jose.verify(jwt, List(rsaJwk), allowed = Set("ML-DSA-65")).isLeft)
    // 鍵の種類が方式と違う JWK は使わない
    assert(Jose.verify(jwt, List(Jose.publicJwk("r1", JwsAlg.ES256, ec.getPublic))).isLeft)
    // 公開鍵で直に確かめる（方式は header から）
    assertEquals(Jose.verifyWith(Jose.sign(JwsAlg.ES256, "e", ec.getPrivate, claims), ec.getPublic), Right(claims))
    assert(Jose.verifyWith(jwt, ec.getPublic).isLeft)
  }

  test("ML-DSA-65 で署名する IdP の知らせを、OidcClient・UserEvents が確かめる（RS256 の鍵だけの IdP の JWT とは混ざらない）") {
    val idp = new FakeIdp(alg = JwsAlg.MlDsa65)
    val now = Instant.now()
    for {
      oidc <- idp.oidc
      ok <- new UserEvents(oidc, IO.pure(now)).verify(idp.sign(idp.claims("u1", now = now)))
      bad <- new UserEvents(oidc, IO.pure(now)).verify(idp.sign(idp.claims("u1", now = now), forged = true))
      rs <- new UserEvents(oidc, IO.pure(now)).verify(FakeIdp.sign(idp.claims("u1", now = now)))
    } yield {
      assert(ok.isRight, ok)
      assert(bad.isLeft)
      assert(rs.isLeft)
    }
  }
}

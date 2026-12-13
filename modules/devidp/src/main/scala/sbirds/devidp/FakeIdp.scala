package sbirds.devidp

import cats.effect.*
import io.circe.Json
import io.circe.syntax.*
import org.http4s.*
import org.http4s.circe.CirceEntityEncoder.*
import org.http4s.client.Client
import sbirds.auth.{Jose, JwsAlg, OidcClient, OidcConfig, UserEvents}

import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.FiniteDuration

/**
 * テスト用の偽の IdP（sruru の代わり. 本番では使わないこと）.
 * 発見の文書と JWKS を返す HttpApp と、その鍵（alg. 既定 RS256. ML-DSA-65 なども選べる）で署名した利用者の変更の知らせ（typ secevent+jwt）を作る.
 * `/auth/user-events` の受け口（`sbirds.http.UserEventRoutes`）を、本物の OidcClient・UserEvents の確かめを通して試すために使う.
 *
 * {{{
 * for {
 *   oidc <- FakeIdp.oidc
 *   app = UserEventRoutes(oidc, handler).orNotFound
 *   ok <- app.run(FakeIdp.post(FakeIdp.revoked(sub, "deleted")))           // 204
 *   bad <- app.run(FakeIdp.post(FakeIdp.revoked(sub, forged = true)))      // 401（JWKS に無い鍵）
 * } yield ()
 * }}}
 */
class FakeIdp(val issuer: String = "https://idp.example.com",
              val clientId: String = "svc",
              val clientSecret: String = "fake-idp-secret-0123456789",
              val alg: JwsAlg = JwsAlg.RS256) {

  val config: OidcConfig = OidcConfig(issuer, clientId, clientSecret, "http://localhost/auth/callback")

  /** JWKS に載せる鍵の kid. */
  val keyId = "k1"

  private val key = Jose.generate(alg)

  /** JWKS に載っていない鍵（偽の署名）. */
  private val otherKey = Jose.generate(alg)

  val jwks: Json = Json.obj("keys" -> Json.arr(Jose.publicJwk(keyId, alg, key.getPublic)))

  val discovery: Json = Json.obj(
    "issuer" -> issuer.asJson,
    "authorization_endpoint" -> s"$issuer/authorize".asJson,
    "token_endpoint" -> s"$issuer/token".asJson,
    "jwks_uri" -> s"$issuer/jwks".asJson,
    "id_token_signing_alg_values_supported" -> List(alg.name).asJson
  )

  /** 発見の文書（/.well-known/openid-configuration）と JWKS（/jwks）を返す. onJwks は JWKS を返すたびに動かす（回数を数えるなど）. */
  def app(onJwks: IO[Unit] = IO.unit): HttpApp[IO] = HttpApp[IO] { req =>
    req.uri.path.renderString match {
      case "/.well-known/openid-configuration" => IO.pure(Response[IO](Status.Ok).withEntity(discovery))
      case "/jwks" => onJwks.as(Response[IO](Status.Ok).withEntity(jwks))
      case _ => IO.pure(Response[IO](Status.NotFound))
    }
  }

  /** この IdP を向いた OidcClient. */
  def oidc: IO[OidcClient] = OidcClient.create(config, Client.fromHttpApp(app()))

  /** この IdP を向いた OidcClient と、JWKS を取った回数. */
  def oidcCounting(minRefetch: FiniteDuration = OidcClient.DefaultMinRefetch): IO[(OidcClient, Ref[IO, Int])] =
    Ref.of[IO, Int](0).flatMap(n =>
      OidcClient.create(config, Client.fromHttpApp(app(n.update(_ + 1))), minRefetch).map((_, n))
    )

  /** 知らせの本文. events の既定は user-updated. profile は user-updated に載せる利用者の値（名前など）. */
  def claims(sub: String,
             events: Json = FakeIdp.updatedEvent,
             now: Instant = Instant.now(),
             aud: Json = clientId.asJson,
             exp: Option[Long] = None,
             profile: Json = Json.obj()): Json =
    Json.obj(
      "iss" -> issuer.asJson,
      "aud" -> aud,
      "iat" -> now.getEpochSecond.asJson,
      "exp" -> exp.getOrElse(now.getEpochSecond + 300).asJson,
      "jti" -> UUID.randomUUID().toString.asJson,
      "sub" -> sub.asJson,
      "events" -> events,
      "claims" -> profile
    )

  /** alg で署名する. forged なら JWKS に無い鍵で（kid は同じ. 署名の合わない偽の JWT）. */
  def sign(payload: Json, typ: String = "secevent+jwt", forged: Boolean = false, kid: String = keyId): String =
    Jose.sign(alg, kid, (if forged then otherKey else key).getPrivate, payload, typ)

  /** user-revoked の知らせの JWT. */
  def revoked(sub: String, reason: String = "disabled", forged: Boolean = false): String =
    sign(claims(sub, FakeIdp.revokedEvent(reason)), forged = forged)

  /** user-updated の知らせの JWT. */
  def updated(sub: String, profile: Json = Json.obj(), forged: Boolean = false): String =
    sign(claims(sub, profile = profile), forged = forged)

  /** `POST /auth/user-events` の要求. */
  def post(jwt: String): Request[IO] =
    Request[IO](Method.POST, Uri.unsafeFromString("/auth/user-events"))
      .withEntity(UrlForm("user_update_token" -> jwt))
}

/** 既定の設定の偽の IdP（issuer https://idp.example.com・client_id svc）. */
object FakeIdp
  extends FakeIdp("https://idp.example.com", "svc", "fake-idp-secret-0123456789", sbirds.auth.JwsAlg.RS256) {

  /** user-updated の events. */
  def updatedEvent: Json = Json.obj(UserEvents.UpdatedEvent -> Json.obj())

  /** user-revoked の events. */
  def revokedEvent(reason: String): Json = Json.obj(UserEvents.RevokedEvent -> Json.obj("reason" -> reason.asJson))
}

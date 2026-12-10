package sbirds.auth

import cats.effect.*
import cats.syntax.all.*
import io.circe.Json
import org.http4s.*
import org.http4s.circe.CirceEntityDecoder.*
import org.http4s.client.Client

import java.time.Instant

/** OIDC プロバイダ向けのクライアント（Authorization Code + PKCE + nonce. ID トークンは署名・iss・aud・exp・nonce を検証する）. */
final class OidcClient private (cfg: OidcConfig,
                                http: Client[IO],
                                meta: Ref[IO, Option[ProviderMetadata]],
                                keys: Ref[IO, List[Json]]) {

  def config: OidcConfig = cfg

  def discover: IO[ProviderMetadata] = meta.get.flatMap {
    case Some(m) => IO.pure(m)
    case None =>
      val url = Uri.unsafeFromString(cfg.issuer.stripSuffix("/") + "/.well-known/openid-configuration")
      http.expect[Json](url).flatMap { j =>
        val c = j.hcursor
        def uri(name: String) = c.get[String](name).toOption.flatMap(s => Uri.fromString(s).toOption)
        val res = for {
          iss <- c.get[String]("issuer").leftMap(_ => "discovery: missing issuer")
          auth <- uri("authorization_endpoint").toRight("discovery: missing authorization_endpoint")
          tok <- uri("token_endpoint").toRight("discovery: missing token_endpoint")
          _ <-
            Either.cond(iss.stripSuffix("/") == cfg.issuer.stripSuffix("/"), (), s"discovery: issuer mismatch ($iss)")
        } yield ProviderMetadata(
          iss,
          auth,
          tok,
          uri("jwks_uri"),
          uri("end_session_endpoint"),
          c.get[List[String]]("id_token_signing_alg_values_supported").getOrElse(Nil).toSet
        )
        IO.fromEither(res.leftMap(new RuntimeException(_))).flatTap(m => meta.set(Some(m)))
      }
  }

  private def fetchKeys(m: ProviderMetadata): IO[List[Json]] =
    m.jwksUri.fold(IO.pure(List.empty[Json]))(u =>
      http.expect[Json](u).map(_.hcursor.get[List[Json]]("keys").getOrElse(Nil))
    )
      .flatTap(keys.set)

  /** 署名を検証する. 鍵が見つからなければ JWKS を取り直してもう一度（IdP の鍵の入れ替え）. */
  private def verifySignature(m: ProviderMetadata, idToken: String): IO[Unit] =
    keys.get.flatMap(ks => if ks.isEmpty then fetchKeys(m) else IO.pure(ks)).flatMap { ks =>
      Jws.verify(idToken, ks, cfg.clientSecret, m.idTokenAlgs) match {
        case Right(_) => IO.unit
        case Left(_) =>
          fetchKeys(m).flatMap(ks2 =>
            IO.fromEither(Jws.verify(idToken, ks2, cfg.clientSecret, m.idTokenAlgs).leftMap(new RuntimeException(_)))
          )
      }
    }

  /** extra は認可の要求に足すパラメータ（login_hint・prompt など）. */
  def authorizationUri(state: String,
                       verifier: String,
                       nonce: String,
                       extra: List[(String, String)] = Nil): IO[Uri] =
    discover.map { m =>
      m.authorizationEndpoint.withQueryParams(
        Map(
          "response_type" -> "code",
          "client_id" -> cfg.clientId,
          "redirect_uri" -> cfg.redirectUri,
          "scope" -> cfg.scopes.mkString(" "),
          "state" -> state,
          "nonce" -> nonce,
          "code_challenge" -> Crypto.pkceChallenge(verifier),
          "code_challenge_method" -> "S256"
        ) ++ extra
      )
    }

  /** 認可コードを ID トークンに交換し、検証済みの Identity を返す. */
  def authenticate(code: String, verifier: String, nonce: String, now: Instant): IO[LoginResult] =
    for {
      m <- discover
      req = Request[IO](Method.POST, m.tokenEndpoint).withEntity(
        UrlForm(
          "grant_type" -> "authorization_code",
          "code" -> code,
          "redirect_uri" -> cfg.redirectUri,
          "client_id" -> cfg.clientId,
          "client_secret" -> cfg.clientSecret,
          "code_verifier" -> verifier
        )
      )
      resp <- http.expect[Json](req)
      idToken <-
        IO.fromEither(resp.hcursor.get[String]("id_token").leftMap(e => new RuntimeException(s"no id_token: $e")))
      _ <- verifySignature(m, idToken)
      claims <- IO.fromEither(IdToken.decodeClaims(idToken).leftMap(new RuntimeException(_)))
      id <- IO.fromEither(IdToken.validate(claims, m.issuer, cfg, nonce, now).leftMap(new RuntimeException(_)))
      _ <- IO.raiseUnless(cfg.allowedGroups.isEmpty || id.groups.exists(cfg.allowedGroups.contains))(
        new LoginDenied("このサービスを使えるグループに所属していません")
      )
    } yield LoginResult(id, idToken)

  /** IdP からもログアウトする URL（end_session_endpoint がなければ None）. */
  def logoutUri(idToken: Option[String], postLogout: String): IO[Option[Uri]] =
    discover.attempt.map(_.toOption.flatMap(_.endSessionEndpoint).map { e =>
      e.withQueryParams(Map("post_logout_redirect_uri" -> postLogout, "client_id" -> cfg.clientId) ++
        idToken.map("id_token_hint" -> _))
    })
}

object OidcClient {
  def create(cfg: OidcConfig, http: Client[IO]): IO[OidcClient] =
    (Ref.of[IO, Option[ProviderMetadata]](None), Ref.of[IO, List[Json]](Nil)).mapN(new OidcClient(cfg, http, _, _))
}

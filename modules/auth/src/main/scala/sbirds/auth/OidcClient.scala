package sbirds.auth

import cats.effect.*
import cats.syntax.all.*
import io.circe.Json
import org.http4s.*
import org.http4s.circe.CirceEntityDecoder.*
import org.http4s.client.Client

import java.time.Instant
import scala.concurrent.duration.*

/** OIDC プロバイダ向けのクライアント（Authorization Code + PKCE + nonce. ID トークンは署名・iss・aud・exp・nonce を検証する）. */
final class OidcClient private (cfg: OidcConfig,
                                http: Client[IO],
                                meta: Ref[IO, Option[ProviderMetadata]],
                                keys: Ref[IO, List[Json]],
                                lastFetch: Ref[IO, Option[FiniteDuration]],
                                minRefetch: FiniteDuration) {

  def config: OidcConfig = cfg

  def discover: IO[ProviderMetadata] = meta.get.flatMap {
    case Some(m) => IO.pure(m)
    case None => fetchMeta
  }

  /** discovery を取って meta に入れる. */
  private def fetchMeta: IO[ProviderMetadata] = {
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

  /**
   * JWKS を取り直す. 前に取ってから minRefetch の間は取らず、手元の鍵を返す
   * （偽の kid の JWT を送り続けて、IdP に JWKS を取らせ続ける踏み台にさせないため. 鍵の入れ替えも minRefetch 待てば通る）.
   * rediscover なら discovery も取り直す（IdP が新しい署名の方式を出し始めたとき、再起動せずに受け入れるため.
   * 取れなければ手元の設定のまま）. 返すのは、使う設定と鍵.
   */
  private def refresh(m: ProviderMetadata, rediscover: Boolean): IO[(ProviderMetadata, List[Json])] =
    IO.monotonic.flatMap { now =>
      lastFetch.modify { last =>
        if last.forall(t => now - t >= minRefetch) then (Some(now), true) else (last, false)
      }
    }.flatMap { due =>
      if !due then (meta.get.map(_.getOrElse(m)), keys.get).tupled // ほかの要求が取り直していれば、その結果を使う
      else
        (if rediscover then fetchMeta.handleError(_ => m) else IO.pure(m)).flatMap(m2 => fetchKeys(m2).tupleLeft(m2))
    }

  /**
   * IdP の鍵（JWKS）で署名を確かめる. 合わなければ discovery と JWKS を取り直してもう一度（IdP の鍵の入れ替え・
   * 署名の方式の追加. 取り直しは minRefetch に 1 回まで）.
   * 署名が合わなければ Left. IdP の設定・鍵を取れないとき（通信の失敗）は例外.
   * ID トークンのほか、IdP が同じ鍵で署名する JWT（利用者の変更の知らせ `UserEvents`）にも使う.
   */
  def checkSignature(jwt: String): IO[Either[String, Unit]] =
    discover.flatMap(checkSignature(_, jwt))

  private def checkSignature(m: ProviderMetadata, jwt: String): IO[Either[String, Unit]] =
    keys.get.flatMap(ks => if ks.isEmpty then refresh(m, rediscover = false).map(_._2) else IO.pure(ks)).flatMap { ks =>
      Jws.verify(jwt, ks, cfg.clientSecret, m.idTokenAlgs) match {
        case r @ Right(_) => IO.pure(r)
        case l @ Left(_) =>
          refresh(m, rediscover = true).map { (m2, ks2) =>
            // 取り直さなかった（間隔の内）なら、同じ設定・鍵なので確かめ直さない
            if (ks2 eq ks) && (m2 eq m) then l else Jws.verify(jwt, ks2, cfg.clientSecret, m2.idTokenAlgs)
          }
      }
    }

  /** 署名を検証する（合わなければ例外）. */
  private def verifySignature(m: ProviderMetadata, idToken: String): IO[Unit] =
    checkSignature(m, idToken).flatMap(r => IO.fromEither(r.leftMap(new RuntimeException(_))))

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
        idToken.filter(_.length <= OidcClient.MaxIdTokenHint).map("id_token_hint" -> _))
    })
}

object OidcClient {

  /**
   * URL に id_token_hint として入れる id_token の長さの上限. ML-DSA の id_token（5 KB ほど）は URL の上限を超えるおそれがあるので
   * 入れず、client_id だけで知らせる（OIDC RP-Initiated Logout で認められている）.
   */
  val MaxIdTokenHint: Int = 2048

  /** discovery・JWKS を取り直す間隔の下限の既定. */
  val DefaultMinRefetch: FiniteDuration = 60.seconds

  /** minRefetch: discovery・JWKS を取り直す間隔の下限（署名が合わない JWT が続いても、この間に 1 回しか取らない）. */
  def create(cfg: OidcConfig, http: Client[IO], minRefetch: FiniteDuration = DefaultMinRefetch): IO[OidcClient] =
    (
      Ref.of[IO, Option[ProviderMetadata]](None),
      Ref.of[IO, List[Json]](Nil),
      Ref.of[IO, Option[FiniteDuration]](None)
    ).mapN(new OidcClient(cfg, http, _, _, _, minRefetch))
}

package sbirds.links

import cats.effect.*
import cats.syntax.all.*
import io.circe.Json
import io.circe.parser.parse
import org.http4s.*
import org.http4s.client.Client
import org.http4s.headers.{Accept, Authorization}
import sbirds.auth.{Crypto, SecretBox}

import java.util.UUID
import scala.concurrent.duration.*

/**
 * Google の API に OAuth 2.0（認可コード + PKCE）でつなぐ設定. scope は求めるスコープ（空白で区切る）.
 * authUrl・tokenUrl・revokeUrl はテストで差し替えるためのもの.
 */
final case class GoogleConfig(clientId: String,
                              clientSecret: String,
                              scope: String,
                              authUrl: String = "https://accounts.google.com/o/oauth2/v2/auth",
                              tokenUrl: String = "https://oauth2.googleapis.com/token",
                              revokeUrl: String = "https://oauth2.googleapis.com/revoke")

object GoogleConfig {

  /** 環境変数 GOOGLE_CLIENT_ID・GOOGLE_CLIENT_SECRET（2つ揃えたときだけ）から読む. 片方だけなら Left. */
  def fromEnv(scope: String, env: String => Option[String] = sys.env.get): Either[String, Option[GoogleConfig]] = {
    def opt(k: String) = env(k).map(_.trim).filter(_.nonEmpty)
    (opt("GOOGLE_CLIENT_ID"), opt("GOOGLE_CLIENT_SECRET")) match {
      case (Some(i), Some(s)) => Right(Some(GoogleConfig(i, s, scope)))
      case (None, None) => Right(None)
      case _ => Left("GOOGLE_CLIENT_ID・GOOGLE_CLIENT_SECRET は2つとも設定してください")
    }
  }
}

/**
 * Google との連携（利用者ごと）. 許可してもらったときの refresh token を box で暗号化して integration_token に保存し
 * （連携先の名前は provider. 兄弟のサービスと同じ表）、呼ぶときに 1 時間のアクセストークンに替えて覚えておく.
 * Google は login_hint にメールアドレスを求めるので、IdP の sub は渡さない（トークンの持ち主は確かめない）.
 */
final class GoogleLink(val cfg: GoogleConfig,
                       http: Client[IO],
                       val store: IntegrationTokenStore,
                       box: SecretBox,
                       cache: Ref[IO, Map[UUID, (String, Long)]],
                       val provider: String = "google")
  extends OAuthLink {

  private def context(uid: UUID): String = LinkClient.tokenContext(uid, provider)

  private def refreshToken(uid: UUID): IO[Option[String]] =
    store.token(uid, provider).map(_.flatMap(box.decrypt(_, context(uid))))

  def connected(uid: UUID): IO[Boolean] = refreshToken(uid).map(_.isDefined)

  def authorizeUrl(uid: UUID, redirectUri: String, returnTo: String, loginHint: Option[String]): IO[String] = {
    val state = Crypto.randomToken(24)
    val verifier = Crypto.randomToken(48)
    store.saveState(state, uid, provider, verifier, returnTo, java.time.Instant.now().plusSeconds(600)).as(
      Uri.unsafeFromString(cfg.authUrl).withQueryParams(Map(
        "response_type" -> "code",
        "client_id" -> cfg.clientId,
        "redirect_uri" -> redirectUri,
        "scope" -> cfg.scope,
        "state" -> state,
        "code_challenge" -> Crypto.pkceChallenge(verifier),
        "code_challenge_method" -> "S256",
        // refresh token を受け取る（2回目以降の許可でも出させる）
        "access_type" -> "offline",
        "prompt" -> "consent",
        "include_granted_scopes" -> "true"
      )).renderString
    )
  }

  def takeState(state: String): IO[Option[(UUID, String, String)]] = store.takeState(state, provider)

  def exchange(uid: UUID,
               code: String,
               verifier: String,
               redirectUri: String,
               expectedSub: Option[String]): IO[LinkClient.Exchanged] =
    token(UrlForm(
      "grant_type" -> "authorization_code",
      "code" -> code,
      "redirect_uri" -> redirectUri,
      "code_verifier" -> verifier
    )).flatMap {
      case GoogleLink.Token.Ok(access, refresh, expires) =>
        refresh match {
          case Some(r) =>
            store.saveToken(uid, provider, box.encrypt(r, context(uid))) *>
              remember(uid, access, expires).as(LinkClient.Exchanged.Connected)
          // refresh token が無いと 1 時間で使えなくなるので、保存しない
          case None => revoke(access).as(LinkClient.Exchanged.Failed)
        }
      case _ => IO.pure(LinkClient.Exchanged.Failed)
    }

  def disconnect(uid: UUID): IO[Unit] =
    refreshToken(uid).flatMap(_.traverse_(revoke)) *> forget(uid) *> store.deleteToken(uid, provider)

  /** 本人のアクセストークン（覚えていて期限まで 1 分以上あればそれ. 無ければ refresh token で受け取り直す）. */
  def accessToken(uid: UUID): IO[Either[LinkFailure, String]] =
    IO.realTime.map(_.toMillis).flatMap(now =>
      cache.get.map(_.get(uid).filter(_._2 - 60000 > now).map(_._1)).flatMap {
        case Some(t) => IO.pure(Right(t))
        case None =>
          refreshToken(uid).flatMap {
            case None => IO.pure(Left(LinkFailure.NotConnected))
            case Some(r) =>
              token(UrlForm("grant_type" -> "refresh_token", "refresh_token" -> r)).flatMap {
                case GoogleLink.Token.Ok(a, _, exp) => remember(uid, a, exp).as(Right(a))
                // 取り消された・期限切れ（invalid_grant など）: 保存していた refresh token を消す
                case GoogleLink.Token.Rejected => store.deleteToken(uid, provider).as(Left(LinkFailure.Expired))
                case GoogleLink.Token.Unreachable(e) => IO.pure(Left(LinkFailure.Unreachable(e)))
              }
          }
      }
    )

  /** 本人のトークンで呼ぶ. 401 なら覚えたアクセストークンを捨てて 1 回だけ呼び直す. 成功のときだけ ok で応答を読む. */
  def call[A](uid: UUID, req: Request[IO], timeout: FiniteDuration = 15.seconds)(
    ok: Response[IO] => IO[A]): IO[Either[LinkFailure, A]] = {
    def once: IO[Either[LinkFailure, Either[Status, A]]] =
      accessToken(uid).flatMap {
        case Left(f) => IO.pure(Left(f))
        case Right(t) =>
          http.run(req.putHeaders(Authorization(Credentials.Token(AuthScheme.Bearer, t)))).use(r =>
            if r.status.isSuccess then ok(r).map(a => Right(Right(a))) else IO.pure(Right(Left(r.status)))
          ).timeout(timeout).handleError(e => Left(LinkFailure.Unreachable(e)))
      }
    once.flatMap {
      case Right(Left(Status.Unauthorized)) => forget(uid) *> once
      case other => IO.pure(other)
    }.map {
      case Left(f) => Left(f)
      case Right(Right(a)) => Right(a)
      case Right(Left(Status.Unauthorized)) => Left(LinkFailure.Expired)
      case Right(Left(st)) => Left(LinkFailure.Rejected(st.code))
    }
  }

  private def remember(uid: UUID, access: String, expiresAt: Long): IO[Unit] =
    cache.update(_ + (uid -> (access, expiresAt)))

  private def forget(uid: UUID): IO[Unit] = cache.update(_ - uid)

  /** Google のトークンの入口（クライアントの認証は本文に入れる）. */
  private def token(form: UrlForm): IO[GoogleLink.Token] = {
    val body = form + ("client_id" -> cfg.clientId) + ("client_secret" -> cfg.clientSecret)
    val req = Request[IO](Method.POST, Uri.unsafeFromString(cfg.tokenUrl)).withEntity(body)
      .putHeaders(Accept(MediaType.application.json))
    IO.realTime.map(_.toMillis).flatMap(now =>
      http.run(req).use(r =>
        r.body.take(1024 * 1024).through(fs2.text.utf8.decode).compile.string.map { s =>
          val c = parse(s).getOrElse(Json.obj()).hcursor
          c.get[String]("access_token").toOption.filter(t => t.nonEmpty && r.status.isSuccess) match {
            case Some(a) =>
              GoogleLink.Token.Ok(
                a,
                c.get[String]("refresh_token").toOption.filter(_.nonEmpty),
                now + c.get[Long]("expires_in").getOrElse(3600L) * 1000
              )
            // 断られたのは invalid_grant（取り消された・期限切れ）だけ. Google の側の不調や、こちらの設定の誤りで連携を消さない
            case None if c.get[String]("error").contains("invalid_grant") => GoogleLink.Token.Rejected
            case None => GoogleLink.Token.Unreachable(new Exception(s"token endpoint: ${r.status.code}"))
          }
        }
      ).timeout(15.seconds).handleError(GoogleLink.Token.Unreachable(_))
    )
  }

  /** トークンを失効させる（届かなくても何もしない）. */
  private def revoke(token: String): IO[Unit] =
    http.run(Request[IO](Method.POST, Uri.unsafeFromString(cfg.revokeUrl)).withEntity(UrlForm("token" -> token)))
      .use(_ => IO.unit).timeout(10.seconds).handleError(_ => ())
}

object GoogleLink {

  def create(cfg: GoogleConfig,
             http: Client[IO],
             store: IntegrationTokenStore,
             box: SecretBox,
             provider: String = "google"): IO[GoogleLink] =
    Ref.of[IO, Map[UUID, (String, Long)]](Map.empty).map(new GoogleLink(cfg, http, store, box, _, provider))

  /** トークンの入口の結果. expiresAt はミリ秒. */
  enum Token {
    case Ok(access: String, refresh: Option[String], expiresAt: Long)
    case Rejected
    case Unreachable(cause: Throwable)
  }

  /** Google カレンダーの予定を作る・変える（primary のカレンダー）. */
  val CalendarScope: String = "https://www.googleapis.com/auth/calendar.events"

  /** Google ToDo リストのタスクを作る・変える（期日のあるタスクは Google カレンダーの ToDo にも出る）. */
  val TasksScope: String = "https://www.googleapis.com/auth/tasks"
}

package sbirds.links

import cats.effect.*
import cats.syntax.all.*
import org.http4s.*
import org.http4s.client.Client
import org.http4s.headers.Authorization
import io.circe.Json
import org.http4s.circe.CirceEntityCodec.*
import sbirds.auth.{Crypto, OAuthToken, SecretBox}
import sbirds.observe.Log
import sbirds.shared.LibErrorCode

import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

/**
 * 兄弟のサービスに OAuth 2.0（認可コード + PKCE）でつなぐ設定. url は画面から開く URL、internalUrl はサーバーから呼ぶ URL（省けば url）.
 * scope は求めるスコープ（"read write" など）.
 */
final case class LinkConfig(provider: String,
                            url: String,
                            internalUrl: String,
                            clientId: String,
                            clientSecret: String,
                            scope: String = "read")

object LinkConfig {

  /**
   * 環境変数 {prefix}_URL・{prefix}_CLIENT_ID・{prefix}_CLIENT_SECRET（3つ揃えたときだけ）と {prefix}_INTERNAL_URL から読む.
   * 3つとも無ければ Right(None)、一部だけなら Left.
   */
  def fromEnv(prefix: String,
              provider: String,
              scope: String = "read",
              env: String => Option[String] = sys.env.get): Either[String, Option[LinkConfig]] = {
    def opt(k: String) = env(s"${prefix}_$k").map(_.trim).filter(_.nonEmpty)
    (opt("URL"), opt("CLIENT_ID"), opt("CLIENT_SECRET")) match {
      case (Some(u), Some(i), Some(s)) =>
        val url = u.stripSuffix("/")
        Right(Some(LinkConfig(provider, url, opt("INTERNAL_URL").map(_.stripSuffix("/")).getOrElse(url), i, s, scope)))
      case (None, None, None) => Right(None)
      case _ => Left(s"${prefix}_URL・${prefix}_CLIENT_ID・${prefix}_CLIENT_SECRET は3つとも設定してください")
    }
  }
}

/** 連携したトークンで呼んだときの失敗. */
enum LinkFailure {

  /** 連携していない. */
  case NotConnected

  /** トークンが失効していた（401. 保存していたトークンは消した）. */
  case Expired

  /** 相手が成功以外の状態を返した. */
  case Rejected(
    status: Int)

  /** つながらなかった・時間切れ. */
  case Unreachable(
    cause: Throwable)
}

/**
 * 兄弟のサービスとの連携（クライアントの側）. 各ユーザーが相手の許可の画面で許可し、受け取ったトークンを box で暗号化して保存する
 * （表は integration_state・integration_token. マイグレーションは各サービス）.
 */
final class LinkClient(val cfg: LinkConfig, http: Client[IO], val store: IntegrationTokenStore, box: SecretBox)
  extends OAuthLink {

  def provider: String = cfg.provider

  /** サーバーから呼ぶ相手の URL. */
  def api(path: String): Uri = Uri.unsafeFromString(cfg.internalUrl.stripSuffix("/") + path)

  private def basic = OAuthToken.basic(cfg.clientId, cfg.clientSecret)

  def bearer(token: String): Authorization = Authorization(Credentials.Token(AuthScheme.Bearer, token))

  def token(uid: UUID): IO[Option[String]] = store.token(uid, provider).map(_.flatMap(box.decrypt(_, context(uid))))

  private def context(uid: UUID): String = LinkClient.tokenContext(uid, provider)

  def connected(uid: UUID): IO[Boolean] = token(uid).map(_.isDefined)

  /**
   * 連携を始める: state と PKCE の verifier を10分保存し、相手の許可の画面の URL を返す.
   * loginHint は連携を始めた利用者の IdP の sub（相手は、別の利用者がログインしていれば許可させない. 無ければ付けない）.
   */
  def authorizeUrl(uid: UUID, redirectUri: String, returnTo: String, loginHint: Option[String]): IO[String] = {
    val state = Crypto.randomToken(24)
    val verifier = Crypto.randomToken(48)
    store.saveState(state, uid, provider, verifier, returnTo, Instant.now().plusSeconds(600)).as(
      Uri.unsafeFromString(s"${cfg.url.stripSuffix("/")}/oauth/authorize").withQueryParams(Map(
        "response_type" -> "code",
        "client_id" -> cfg.clientId,
        "redirect_uri" -> redirectUri,
        "scope" -> cfg.scope,
        "state" -> state,
        "code_challenge" -> Crypto.pkceChallenge(verifier),
        "code_challenge_method" -> "S256"
      ) ++ loginHint.filter(_.nonEmpty).map("login_hint" -> _)).renderString
    )
  }

  /** 許可の画面からの戻り: state を取り出す（1回だけ. 期限切れなら None）. (ユーザー, verifier, 戻り先). */
  def takeState(state: String): IO[Option[(UUID, String, String)]] = store.takeState(state, provider)

  /**
   * 認可コードをトークンに替えて保存する（トークンの入口は {internalUrl}/oauth/token. クライアントの認証は Basic）.
   * expectedSub（連携を始めた利用者の IdP の sub）と、応答の sub（トークンの持ち主. sbirds の拡張の項目）が違えば、
   * トークンを失効させて保存せず AccountMismatch を返す.
   */
  def exchange(uid: UUID,
               code: String,
               verifier: String,
               redirectUri: String,
               expectedSub: Option[String]): IO[LinkClient.Exchanged] = {
    val form = UrlForm(
      "grant_type" -> "authorization_code",
      "code" -> code,
      "redirect_uri" -> redirectUri,
      "code_verifier" -> verifier
    )
    OAuthToken.send(http, api("/oauth/token"), form, Some(basic), 15.seconds).flatMap {
      // 相手が古い版で sub を返さないときは確かめずに保存する（今までどおり. 保存した後は LinkAccountCheck で確かめる）
      case Right(t) if LinkClient.mismatched(expectedSub, t.sub) =>
        revoke(t.access) *>
          Log.report(LibErrorCode.LinkAccountMismatch, s"provider=$provider user=$uid")
            .as(LinkClient.Exchanged.AccountMismatch)
      case Right(t) =>
        store.saveToken(uid, provider, box.encrypt(t.access, context(uid))).as(LinkClient.Exchanged.Connected)
      case Left(_) => IO.pure(LinkClient.Exchanged.Failed)
    }
  }

  /** 相手のトークンを失効させる（届かなくても何もしない）. */
  def revoke(token: String): IO[Unit] =
    http.run(Request[IO](Method.POST, api("/oauth/revoke")).withEntity(UrlForm("token" -> token)).putHeaders(basic))
      .use(_ => IO.unit).timeout(10.seconds).handleError(_ => ())

  /** 連携をやめる（相手のトークンも失効させる. 相手に届かなくても、こちらでは消す）. */
  def disconnect(uid: UUID): IO[Unit] =
    token(uid).flatMap(_.traverse_(revoke)) *> store.deleteToken(uid, provider)

  /**
   * トークンの持ち主を相手に問い合わせる（{internalUrl}/oauth/whoami. クライアントの認証は Basic. トークンは本文で送る）.
   * 相手が古い版で入口が無い・届かない・読めないときは Unknown.
   */
  def owner(token: String): IO[LinkClient.Owner] = LinkClient.owner(http, api("/oauth/whoami"), basic, token)

  /**
   * 保存しているトークンを 1 件ずつ、相手に持ち主を問い合わせて確かめ、連携を始めた利用者（subOf）と違うものを失効させて消す
   * （v0.5.30 より前に、別のアカウントで許可したトークンが混ざって保存されていたときの片付け）. 消した数を返す.
   * 相手に届かない・古い版で入口が無い（Unknown）ときは、そこで止めて何も消さない. sub の分からない利用者・トークンは飛ばす.
   */
  def verifyStored(subOf: UUID => IO[Option[String]]): IO[Int] =
    store.tokens(provider).flatMap(ts =>
      LinkAccountCheck.verifyAll[(UUID, String)](
        ts,
        (uid, enc) => IO.pure(box.decrypt(enc, context(uid))),
        (uid, _) => subOf(uid),
        owner,
        (item, t) => revoke(t) *> store.deleteTokenIf(item._1, provider, item._2),
        (uid, _) => s"provider=$provider user=$uid"
      )
    )

  /** 本人のトークンで呼ぶ. 401 ならトークンを消して Expired. 成功のときだけ ok で応答を読む. */
  def call[A](uid: UUID, req: Request[IO], timeout: FiniteDuration = 15.seconds)(
    ok: Response[IO] => IO[A]): IO[Either[LinkFailure, A]] =
    token(uid).flatMap {
      case None => IO.pure(Left(LinkFailure.NotConnected))
      case Some(t) =>
        http.run(req.putHeaders(bearer(t))).use { r =>
          if r.status == Status.Unauthorized then store.deleteToken(uid, provider).as(Left(LinkFailure.Expired))
          else if !r.status.isSuccess then IO.pure(Left(LinkFailure.Rejected(r.status.code)))
          else ok(r).map(Right(_))
        }.timeout(timeout).handleError(e => Left(LinkFailure.Unreachable(e)))
    }
}

object LinkClient {

  /**
   * 連携を始めた利用者の sub（expected）と、トークンの持ち主の sub（got. トークンの応答の sub）が違うか.
   * どちらかが分からない（開発用のログイン・sub を返さない古い版の相手）ときは確かめない（false）.
   */
  def mismatched(expected: Option[String], got: Option[String]): Boolean =
    expected.exists(e => got.exists(_ != e))

  /**
   * トークンの持ち主を相手の /oauth/whoami（uri）に問い合わせる（クライアントの認証は auth. トークンは本文で送る）.
   * LinkClient を使わずに自分で連携しているサービスも使う. 相手が古い版で入口が無い・届かない・読めないときは Unknown.
   */
  def owner(http: Client[IO], uri: Uri, auth: Authorization, token: String): IO[Owner] =
    http.run(Request[IO](Method.POST, uri).withEntity(UrlForm("token" -> token)).putHeaders(auth))
      .use { r =>
        if !r.status.isSuccess then IO.pure(Owner.Unknown)
        else
          r.as[Json].map { j =>
            val c = j.hcursor
            c.get[Boolean]("active").toOption match {
              case Some(true) => c.get[String]("sub").toOption.filter(_.nonEmpty).fold(Owner.NoSub)(Owner.Sub(_))
              case Some(false) => Owner.Inactive
              case None => Owner.Unknown
            }
          }
      }.timeout(15.seconds).handleError(_ => Owner.Unknown)

  /** 認可コードをトークンに替えた結果. */
  enum Exchanged {

    /** 保存した. */
    case Connected

    /** 受け取れなかった. */
    case Failed

    /** 連携を始めた利用者と、相手で許可した利用者が違った（トークンは失効させ、保存していない）. */
    case AccountMismatch
  }

  /** トークンの持ち主の問い合わせの結果. */
  enum Owner {

    /** 持ち主の IdP の sub. */
    case Sub(
      sub: String)

    /** 持ち主はいるが sub が無い（開発用のログインなど）. */
    case NoSub

    /** 相手が知らない・失効したトークン. */
    case Inactive

    /** 相手が古い版で入口が無い・届かない・読めない. */
    case Unknown
  }

  /**
   * integration_token.token_enc の暗号化の文脈（`integration_token.token_enc:<利用者>:<相手>`.
   * SecretRewrap.IntegrationToken と同じ形）. サービスが integration_token を自分で読み書きするときも、これを使う.
   */
  def tokenContext(uid: UUID, provider: String): String =
    SecretBox.context("integration_token", "token_enc", s"$uid:$provider")
}

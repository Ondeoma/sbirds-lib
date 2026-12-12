package sbirds.http

import cats.effect.*
import org.http4s.*
import org.http4s.dsl.io.*
import sbirds.auth.{OidcClient, UserEvent, UserEventHandler, UserEvents}
import sbirds.shared.{AppError, LibErrorCode}

/**
 * IdP（sruru）からの利用者の変更の知らせの受け口（`POST /auth/user-events`）.
 * 本文は application/x-www-form-urlencoded の `user_update_token=<JWT>`（sruru のクライアントの user_update_uri に登録する）.
 * JWT を `UserEvents` で確かめ、`UserEventHandler` を呼ぶ（Updated: restored → updated. Revoked: revoked）.
 *
 * 応答: 成功は 204. 本文の誤りは 400（SBL-1006）、大きすぎる本文は 413（SBL-1005）、JWT を確かめられなければ 401（SBL-1007）、
 * handler の失敗・IdP の鍵を取れないときは 500（SBL-9401. sruru が送り直す）. 失敗はすべてコード付きでログに出す.
 *
 * Cookie（画面のセッション）を使わず、署名付きの JWT だけで確かめるので、CSRF の確認（`Csrf`）の対象外.
 * sruru からの要求には Cookie が付かないので、Csrf を全体に掛けているサービスでもそのまま通る（`Csrf.cookieAuth` は Cookie の無い要求を確かめない）.
 * ログインを求める認証の外（`authed` などより前）につなぐ.
 */
object UserEventRoutes {

  /** 受け口のパス. */
  val Path = "/auth/user-events"

  /** 本文の上限（JWT 1 つ分. 名前などのクレームが入っても十分な大きさ）. */
  val MaxBodyBytes: Long = 64L * 1024

  /** OIDC のクライアントの設定（issuer・client_id）と鍵で確かめる. */
  def apply(oidc: OidcClient, handler: UserEventHandler): HttpRoutes[IO] =
    apply(new UserEvents(oidc), handler)

  /**
   * OIDC を使うときだけ受け口をつなぐ（無ければ何もつながない＝404）. 各サービスの Main・Routes からはこれを呼ぶ:
   * {{{
   * UserEventRoutes.optional(oidc, idpEvents) <+> ...
   * }}}
   */
  def optional(oidc: Option[OidcClient], handler: UserEventHandler): HttpRoutes[IO] =
    oidc.fold(HttpRoutes.empty[IO])(apply(_, handler))

  def apply(events: UserEvents, handler: UserEventHandler, maxBodyBytes: Long = MaxBodyBytes): HttpRoutes[IO] =
    of(events.verify, handler, maxBodyBytes)

  /** verify は確かめる関数（テストなどで差し替える）. Left は 401、例外は 500. */
  def of(verify: String => IO[Either[String, UserEvent]],
         handler: UserEventHandler,
         maxBodyBytes: Long = MaxBodyBytes): HttpRoutes[IO] =
    HttpRoutes.of[IO] {
      case req @ POST -> Root / "auth" / "user-events" => receive(req, verify, handler, maxBodyBytes)
    }

  private def receive(req: Request[IO],
                      verify: String => IO[Either[String, UserEvent]],
                      handler: UserEventHandler,
                      maxBodyBytes: Long): IO[Response[IO]] =
    token(req, maxBodyBytes).flatMap {
      case Left(res) => IO.pure(res)
      case Right(jwt) =>
        verify(jwt).attempt.flatMap {
          case Left(e) =>
            Errors.respondLogged(LibErrorCode.UserEventFailed, "知らせを確かめられません（IdP の設定・鍵を取れない）", Some(req), Some(e))
          case Right(Left(why)) => Errors.respondLogged(LibErrorCode.UserEventUnverified, why, Some(req))
          case Right(Right(ev)) => handle(req, handler, ev)
        }
    }

  /** 本文から user_update_token を取り出す（読めなければ、その応答）. */
  private def token(req: Request[IO], maxBodyBytes: Long): IO[Either[Response[IO], String]] = {
    val tooLarge = AppError(LibErrorCode.TooLarge)
    BodyLimit.request(req, maxBodyBytes)(tooLarge).as[UrlForm].attempt.flatMap {
      case Left(e) if e eq tooLarge => Errors.respond(tooLarge, Some(req)).map(Left(_))
      case Left(e) =>
        Errors.respondLogged(LibErrorCode.UserEventBadRequest, "本文を読めません", Some(req), Some(e)).map(Left(_))
      case Right(form) =>
        form.getFirst("user_update_token").map(_.trim).filter(_.nonEmpty) match {
          case Some(t) => IO.pure(Right(t))
          case None =>
            Errors.respondLogged(LibErrorCode.UserEventBadRequest, "user_update_token がありません", Some(req)).map(Left(_))
        }
    }
  }

  private def handle(req: Request[IO], handler: UserEventHandler, ev: UserEvent): IO[Response[IO]] =
    UserEventHandler.dispatch(handler, ev).attempt.flatMap {
      case Right(_) => NoContent()
      case Left(e) =>
        val kind = ev match {
          case _: UserEvent.Updated => "updated"
          case UserEvent.Revoked(_, reason) => s"revoked/$reason"
        }
        Errors.respondLogged(LibErrorCode.UserEventFailed, s"sub=${ev.sub} $kind", Some(req), Some(e))
    }
}

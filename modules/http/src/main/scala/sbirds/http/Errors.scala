package sbirds.http

import cats.data.Kleisli
import cats.effect.IO
import org.http4s.*
import org.http4s.circe.CirceEntityEncoder.*
import sbirds.observe.Log
import sbirds.shared.{AppError, ErrorCode, ErrorDto, LibErrorCode}

/**
 * エラーの応答とログ. すべてのエラーの応答はここを通り、コード付きでログに出る
 * （4xx は WARN・5xx は ERROR. 認証の確認のような、よくある 401 は INFO）.
 */
object Errors {

  /** エラーの応答を作り、ログに出す. */
  def respond(e: AppError, req: Option[Request[IO]] = None): IO[Response[IO]] =
    log(e, req).as(Response[IO](Status.fromInt(e.status).getOrElse(Status.InternalServerError)).withEntity(ErrorDto(
      e.message,
      Some(e.code.code)
    )))

  def respond(code: ErrorCode): IO[Response[IO]] = respond(AppError(code))

  def respond(code: ErrorCode, detail: String): IO[Response[IO]] = respond(AppError(code, detail))

  /**
   * エラーの応答を作り、ログに出す. logDetail はログにだけ出し、利用者には code の既定の文言を返す
   * （ログインの失敗の理由など、利用者に見せない詳細があるとき）.
   */
  def respondLogged(code: ErrorCode,
                    logDetail: String,
                    req: Option[Request[IO]] = None,
                    cause: Option[Throwable] = None): IO[Response[IO]] =
    log(AppError(code, Some(logDetail), cause), req).as(
      Response[IO](Status.fromInt(code.status).getOrElse(Status.InternalServerError))
        .withEntity(ErrorDto(code.message, Some(code.code)))
    )

  /** ログの1行: [SKEA-2001] 404 タスクが見つかりません: その場の文言 (GET /api/tasks/{id}) */
  def log(e: AppError, req: Option[Request[IO]] = None): IO[Unit] = {
    val where = req.fold("")(r => s" (${r.method} ${sbirds.observe.HttpTelemetry.route(r.pathInfo.renderString)})")
    Log.report(e.code, e.detail.filter(_ != e.code.message).getOrElse("") + where, e.cause.orNull)
  }

  /** 応答を返さない処理（バックグラウンドの処理など）のエラーをコード付きでログに出す. */
  def report(code: ErrorCode, detail: String, cause: Throwable | Null = null): IO[Unit] =
    Log.report(code, detail, cause)

  /**
   * 予期しない例外をコード付きの 500 にする（AppError ならそのコードの応答）. HttpApp の一番外側に付ける.
   * code はサービスの「予期しないエラー」のコード（省略すると SBL-9001）.
   */
  def handle(app: HttpApp[IO], code: ErrorCode = LibErrorCode.Unexpected): HttpApp[IO] = Kleisli { req =>
    app.run(req).handleErrorWith(failed(req, code))
  }

  /**
   * 処理の中で起きた例外の応答. 本文が読めない・形が違う（MessageFailure）は badBody（パーサーの文は返さない）、
   * それ以外は handle で unexpected（例外の文は返さず、コード付きでログにだけ残す）. HttpApp の一番外側に付ける.
   * where を渡すと、MessageFailure の cause を付けず、where の文言だけをログに出す（パーサーの文言に本文の中身が入るのを避けるとき）.
   */
  def recovered(app: HttpApp[IO],
                badBody: ErrorCode,
                unexpected: ErrorCode,
                where: Option[MessageFailure => String] = None): HttpApp[IO] = handle(
    Kleisli(req =>
      app.run(req).handleErrorWith {
        case e: MessageFailure =>
          respond(where.fold(AppError(badBody, None, Some(e)))(w => AppError(badBody, Some(w(e)))))
        case e => IO.raiseError(e)
      }
    ),
    unexpected
  )

  private def failed(req: Request[IO], code: ErrorCode)(e: Throwable): IO[Response[IO]] = e match {
    case e: AppError => respond(e, Some(req))
    // 大きすぎる本文（MessageFailure の一種なので先に）
    case _: org.http4s.server.middleware.EntityLimiter.EntityTooLarge =>
      respond(AppError(LibErrorCode.TooLarge), Some(req))
    // 本文の読み取りの失敗: パーサーの文言は利用者に返さない（ログには cause として出る）
    case e: MessageFailure => respond(AppError(LibErrorCode.BadBody, None, Some(e)), Some(req))
    case e => respond(AppError(code, None, Some(e)), Some(req))
  }
}

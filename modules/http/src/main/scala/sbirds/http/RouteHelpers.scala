package sbirds.http

import cats.effect.IO
import io.circe.Decoder
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.dsl.Http4sDsl
import sbirds.shared.{AppError, ErrorCode}

import java.util.UUID

/**
 * 各サービスの RouteSupport の共通部分（本文の読み取り・クエリ・パスの UUID・302）.
 * {{{
 * trait RouteSupport extends sbirds.http.RouteHelpers {
 *   protected def bodyInvalid = ErrorCode.RequestBodyInvalid
 *   …認証（authed など）はサービスごと…
 * }
 * }}}
 */
trait RouteHelpers extends Http4sDsl[IO] {

  /** 本文が読めないときのエラーコード. */
  protected def bodyInvalid: ErrorCode

  /**
   * 本文の読み取りの途中で投げられた AppError（BodyLimit の「大きすぎる」など）を、そのコードの応答にするか.
   * false なら、ほかの読み取りの失敗と同じく bodyInvalid にする.
   */
  protected def bodyKeepsAppError: Boolean = true

  /**
   * 本文（JSON）を読む. 読めなければ bodyInvalid の応答. 利用者には読めなかった項目の場所（.title など）だけを返し、
   * パーサーの文言はログにだけ出す（cause）.
   */
  protected def body[A: Decoder](req: Request[IO])(f: A => IO[Response[IO]]): IO[Response[IO]] =
    req.as[A].attempt.flatMap {
      case Left(e: AppError) if bodyKeepsAppError => Errors.respond(e)
      case Left(e) =>
        Errors.respond(AppError(bodyInvalid, Some(s"リクエストの内容が正しくありません: ${RouteHelpers.where(e)}"), Some(e)))
      case Right(b) => f(b)
    }

  protected def param(req: Request[IO], k: String): Option[String] = HttpParts.param(req, k)

  /** 1 以上 max 以下の整数のパラメータ（無い・読めないときは default）. */
  protected def intParam(req: Request[IO], k: String, default: Int, max: Int): Int =
    param(req, k).flatMap(_.toIntOption).map(v => math.max(1, math.min(v, max))).getOrElse(default)

  /** パスの UUID（`case GET -> Root / "api" / "tasks" / UuidVar(id)`）. */
  protected object UuidVar {
    def unapply(s: String): Option[UUID] = scala.util.Try(UUID.fromString(s)).toOption
  }

  protected def redirect(to: String, cookie: Option[ResponseCookie] = None): IO[Response[IO]] =
    IO.pure(HttpParts.redirect(to, cookie))
}

object RouteHelpers {

  /** 本文の読み取りの失敗の場所（JSON の項目のパス. 分からなければ「形式」）. パーサーの文言は入れない. */
  private[http] def where(e: Throwable): String =
    Iterator.iterate(e)(_.getCause).takeWhile(_ != null).take(10).collectFirst {
      case d: io.circe.DecodingFailure => d.pathToRootString.filter(_.nonEmpty).getOrElse("形式")
    }.getOrElse("形式").take(200)
}

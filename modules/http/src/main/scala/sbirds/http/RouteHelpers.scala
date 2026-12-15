package sbirds.http

import cats.effect.IO
import io.circe.{Decoder, Encoder}
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.dsl.Http4sDsl
import sbirds.shared.{AppError, ErrorCode, LibErrorCode}

import java.util.UUID

/**
 * 各サービスの RouteSupport の共通部分（エラーの応答・処理の結果の応答・本文の読み取り・クエリ・パスの UUID・302・操作した人のログ）.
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

  /** 本文が上限（[[bodyLimited]]）を超えたときのエラーコード. */
  protected def bodyTooLarge: ErrorCode = LibErrorCode.TooLarge

  /** エラーの応答（コード付きでログに出る）. detail を省くとコードの既定の文言. */
  protected def err(code: ErrorCode, detail: String | Null = null): IO[Response[IO]] =
    fail(AppError(code, Option(detail)))

  /** 失敗の応答（err もこれを通る. 見出しを足すときは上書きする）. */
  protected def fail(e: AppError): IO[Response[IO]] = Errors.respond(e)

  /** 結果が Right なら f、Left なら失敗の応答. */
  protected def respond[A](r: Res[A])(f: A => IO[Response[IO]]): IO[Response[IO]] = r.flatMap(_.fold(fail, f))

  /** 結果が Right なら 200 の JSON、Left なら失敗の応答. */
  protected def okJson[A: Encoder](r: Res[A]): IO[Response[IO]] = respond(r)(a => Ok(a))

  /** 操作した人を、トレース（スパンの属性）とこの中のログに載せる. */
  protected def withUser[A](id: UUID | String, name: String)(fa: IO[A]): IO[A] =
    sbirds.observe.Telemetry.withUser(id.toString, name)(fa)

  /**
   * 本文（JSON）を読む. 読めなければ bodyInvalid の応答. 利用者には読めなかった項目の場所（.title など）だけを返し、
   * パーサーの文言はログにだけ出す（cause）. 読み取りの途中で投げられた AppError（BodyLimit の「大きすぎる」など）は、そのコードの応答にする.
   */
  protected def body[A: Decoder](req: Request[IO])(f: A => IO[Response[IO]]): IO[Response[IO]] = readBody(req)(f)

  /** 本文の上限（バイト）を掛けてから読む（超えたら bodyTooLarge の応答）. */
  protected def bodyLimited[A: Decoder](req: Request[IO], max: Long)(f: A => IO[Response[IO]]): IO[Response[IO]] =
    readBody(BodyLimit.limited(req, max))(f)

  // body を上限付きに上書きしても、bodyLimited が二重に掛けないよう、読む処理は分けておく
  private def readBody[A: Decoder](req: Request[IO])(f: A => IO[Response[IO]]): IO[Response[IO]] =
    req.as[A].attempt.flatMap {
      case Left(e: AppError) => Errors.respond(e)
      case Left(_: BodyLimit.TooLarge) => err(bodyTooLarge)
      case Left(e) =>
        Errors.respond(AppError(bodyInvalid, Some(s"リクエストの内容が正しくありません: ${RouteHelpers.where(e)}"), Some(e)))
      case Right(b) => f(b)
    }

  /** withUpload の失敗のエラーコード（サービスの ErrorCode にするときは上書きする）. */
  protected def uploadCodes: TempUpload.Codes = TempUpload.Codes.Default

  /** multipart/form-data の file を一時ファイルに受け取る（上限を超えたら uploadCodes.tooLarge. 一時ファイルは f を抜けると消える）. */
  protected def withUpload(req: Request[IO], maxBytes: Long)(f: Upload => IO[Response[IO]]): IO[Response[IO]] =
    TempUpload.multipart(req, maxBytes)(f).flatMap {
      case Right(r) => IO.pure(r)
      case Left(TempUpload.Failure.NotMultipart) => err(uploadCodes.notMultipart)
      case Left(TempUpload.Failure.Missing) => err(uploadCodes.missing)
      case Left(TempUpload.Failure.TooLarge(max)) =>
        err(uploadCodes.tooLarge, s"ファイルが大きすぎます（上限 ${math.max(1, max / 1024 / 1024)}MB）")
    }

  /**
   * 本文の画像（PNG・JPEG・GIF・WebP. 種類は先頭のバイトで決める）を受け取り、(種類, 中身) を f に渡す.
   * max バイトを超えたら tooLarge、画像でなければ unsupported の応答.
   */
  protected def withImage(req: Request[IO], max: Int, tooLarge: ErrorCode, unsupported: ErrorCode)(
    f: (String, Array[Byte]) => IO[Response[IO]]): IO[Response[IO]] =
    req.body.take(max + 1L).compile.to(Array).flatMap { data =>
      if data.length > max then err(tooLarge)
      else sbirds.shared.ImageType.detect(data).fold(err(unsupported))(f(_, data))
    }

  /**
   * 上げたファイル（[[withUpload]]）の画像の種類を f に渡す. 送られた Content-Type が PNG・JPEG・GIF・WebP でない、
   * または中身（先頭のバイト. [[TempUpload.imageType]]）がそのどれでもなければ invalid の応答.
   */
  protected def uploadedImage(up: Upload, invalid: ErrorCode)(f: String => IO[Response[IO]]): IO[Response[IO]] =
    if !sbirds.shared.ImageType.Raster(up.contentType) then err(invalid)
    else TempUpload.imageType(up.path).flatMap(_.fold(err(invalid))(f))

  /** 保存した画像（種類, 中身）の応答（HttpParts.image）. 無ければ notFound の応答. */
  protected def imageOr(found: Option[(String, Array[Byte])], notFound: ErrorCode): IO[Response[IO]] =
    found.fold(err(notFound))((ct, data) => IO.pure(HttpParts.image(ct, data)))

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

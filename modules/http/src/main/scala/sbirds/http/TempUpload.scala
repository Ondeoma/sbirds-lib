package sbirds.http

import cats.effect.*
import fs2.Stream
import fs2.io.file.{Files, Path}
import org.http4s.*
import org.http4s.headers.{`Content-Disposition`, `Content-Type`}
import org.http4s.multipart.Part
import org.typelevel.ci.*
import sbirds.shared.{ErrorCode, ImageType, LibErrorCode}

import java.security.MessageDigest
import java.util.HexFormat

/** 受け取ったファイル（path は一時ファイル. 受け取った処理の中だけで使える）. */
final case class Upload(name: String, contentType: String, path: Path, size: Long)

/**
 * アップロードの本文を一時ファイルに受け取る（メモリに載せない. 上限を超えたら max + 1 バイトで読むのをやめる）.
 * 一時ファイルは f を抜けると消えるので、受け取った後の処理も f の中で行う.
 */
object TempUpload {

  /** multipart の受け取りの失敗のエラーコード（サービスごと. RouteHelpers.withUpload が使う）. */
  final case class Codes(notMultipart: ErrorCode, missing: ErrorCode, tooLarge: ErrorCode)

  object Codes {
    val Default: Codes = Codes(LibErrorCode.BadBody, LibErrorCode.BadBody, LibErrorCode.TooLarge)
  }

  /** multipart の受け取りの失敗. */
  enum Failure {

    /** multipart/form-data として読めない. */
    case NotMultipart

    /** ファイルの部分が無い. */
    case Missing

    /** 上限（バイト）を超えた. */
    case TooLarge(max: Long)
  }

  /**
   * 本文を一時ファイルに受け取り、大きさと、digests に挙げたハッシュ（MessageDigest の名前. 16 進で同じ順）を f に渡す.
   * max を超えたら f は呼ばずに Left(max).
   */
  def receive[A](body: Stream[IO, Byte], max: Long, digests: List[String] = Nil)(
    f: (Path, Long, List[String]) => IO[A]): IO[Either[Long, A]] =
    Files[IO].tempFile.use { tmp =>
      IO(digests.map(MessageDigest.getInstance)).flatMap { ds =>
        val hashed =
          if ds.isEmpty then body.take(max + 1)
          else body.take(max + 1).chunks.evalTap(c => IO { val a = c.toArray; ds.foreach(_.update(a)) }).unchunks
        hashed.through(Files[IO].writeAll(tmp)).compile.drain *> Files[IO].size(tmp).flatMap(size =>
          if size > max then IO.pure(Left(max))
          else f(tmp, size, ds.map(d => HexFormat.of().formatHex(d.digest()))).map(Right(_))
        )
      }
    }

  /**
   * ファイルの画像の種類（先頭の 16 バイトで決める. 送られた Content-Type は信じない）.
   * ファイルが無い・PNG・JPEG・GIF・WebP 以外は None（[[ImageType.detect]]）.
   */
  def imageType(path: Path): IO[Option[String]] =
    Files[IO].isRegularFile(path).ifM(
      Files[IO].readRange(path, 64, 0, 16).compile.to(Array).map(ImageType.detect),
      IO.pure(None)
    )

  /** [[receive]] の、上限を超えたら tooLarge を返す版（f の結果も Either）. */
  def receiveOr[E, A](body: Stream[IO, Byte], max: Long)(tooLarge: => E)(
    f: (Path, Long) => IO[Either[E, A]]): IO[Either[E, A]] =
    receive(body, max)((tmp, size, _) => f(tmp, size)).map(_.fold(_ => Left(tooLarge), identity))

  /**
   * multipart/form-data の field のファイルを一時ファイルに受け取る. 大きい部分は memoryMax を超えたところで一時ファイルに書く
   * （既定のデコーダーは全体をメモリに載せるので、同時のアップロードでメモリを使い切る）.
   */
  def multipart[A](req: Request[IO], maxBytes: Long, field: String = "file", memoryMax: Int = 1024 * 1024)(
    f: Upload => IO[A]): IO[Either[Failure, A]] =
    EntityDecoder.mixedMultipartResource[IO](maxSizeBeforeWrite = memoryMax).use(dec =>
      dec.decode(req, strict = true).value.attempt.flatMap {
        case Right(Right(mp)) =>
          mp.parts.find(_.name.contains(field)) match {
            case None => IO.pure(Left(Failure.Missing))
            case Some(part) =>
              val up = Upload(fileName(partFileName(part)), contentType(part.contentType), _, _)
              receive(part.body, maxBytes)((tmp, size, _) => f(up(tmp, size))).map(_.left.map(Failure.TooLarge(_)))
          }
        case _ => IO.pure(Left(Failure.NotMultipart))
      }
    )

  /**
   * 部分のファイル名. filename*（RFC 5987 の UTF-8. MCP のツールからの添付など）があればそれ、無ければ filename
   * （http4s の Part.filename は filename* を読まない）.
   */
  def partFileName(part: Part[IO]): Option[String] =
    part.headers.get[`Content-Disposition`].flatMap(_.parameters.get(ci"filename*")).filter(_.trim.nonEmpty)
      .orElse(part.filename)

  /**
   * 保存・表示に使うファイル名（前後の空白を除き、パスの区切り・制御文字〈NUL・改行など〉・文字の向きを変える文字を _ にして 200 文字まで.
   * 空なら fallback）.
   */
  def fileName(raw: Option[String], fallback: String = "file"): String =
    raw.map(_.trim.replaceAll("[\\\\/\\p{Cntrl}\\u202A-\\u202E\\u2066-\\u2069]", "_").take(200)).filter(_.nonEmpty)
      .getOrElse(fallback)

  /** Content-Type の種類（charset などの引数を除いた type/subtype. 無ければ application/octet-stream）. */
  def contentType(ct: Option[`Content-Type`]): String =
    ct.map(c => s"${c.mediaType.mainType}/${c.mediaType.subType}").getOrElse("application/octet-stream")
}

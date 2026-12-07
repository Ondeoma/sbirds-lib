package sbirds.storage

import cats.effect.*
import fs2.Stream
import fs2.io.file.{Files, Path}

/**
 * 取り出した中身の情報. size は返す中身の大きさ、total は全体の大きさ、range は返す範囲（範囲を指定して読んだとき. 両端を含む）.
 * 範囲を指定しても、保存先が全体を返したときは range が None になる（そのときは全体として返す）.
 */
final case class BlobMeta(contentType: String, size: Long, total: Long, range: Option[(Long, Long)])

object BlobMeta {

  /** 全体を返すとき. */
  def apply(contentType: String, size: Long): BlobMeta = new BlobMeta(contentType, size, size, None)
}

/** バイナリ(添付ファイル)の保存先。S3 互換ストレージ（開発は ScalaS3）。 */
trait BlobStore {
  def put(key: String, file: Path, contentType: String): IO[Unit]
  def get(key: String): IO[Option[(BlobMeta, Stream[IO, Byte])]]

  /**
   * 範囲を指定して読む（HTTP の Range）. range は (開始, 終了). 終了が None なら最後まで. 範囲が中身の外なら None.
   * 既定の実装は範囲を見ずに全体を返す（meta.range は None）. 範囲を扱える保存先（S3BlobStore）は上書きする.
   */
  def get(key: String, range: Option[(Long, Option[Long])]): IO[Option[(BlobMeta, Stream[IO, Byte])]] = get(key)
  def delete(key: String): IO[Unit]

  /** 中身を別のキーに複製する（ページの複製用）。元がなければ false。 */
  def copy(from: String, to: String): IO[Boolean]

  /**
   * 置いてあるか. 既定の実装は読み始めてすぐにやめる（最初のかたまりだけ読む）.
   * 中身を読まずに確かめられる保存先（S3BlobStore）は上書きする.
   */
  def exists(key: String): IO[Boolean] = get(key).flatMap {
    case Some((_, body)) => body.head.compile.drain.as(true)
    case None => IO.pure(false)
  }

  /** 中身をファイルに書き出す（既にあれば上書き）。元がなければ false。 */
  def download(key: String, to: Path): IO[Boolean] = get(key).flatMap {
    case Some((_, body)) => body.through(Files[IO].writeAll(to)).compile.drain.as(true)
    case None => IO.pure(false)
  }
}

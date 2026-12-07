package sbirds.storage

import cats.effect.*
import fs2.Stream
import fs2.io.file.Path

import java.util.concurrent.ConcurrentHashMap
import scala.jdk.CollectionConverters.*

/** メモリに置く BlobStore（テストや、S3 を使わない試し用. 範囲の読み出しも扱う）. */
final class MemoryBlobStore extends BlobStore {
  private val data = new ConcurrentHashMap[String, (Array[Byte], String)]()

  /** 置いてあるキーの一覧（並べ替え済み）. */
  def keys: List[String] = data.keySet().asScala.toList.sorted

  /** 置いてある中身（テストで確かめる用）. */
  def bytes(key: String): Option[Array[Byte]] = Option(data.get(key)).map(_._1)

  def put(key: String, file: Path, contentType: String): IO[Unit] =
    IO.blocking(java.nio.file.Files.readAllBytes(file.toNioPath)).map(b => data.put(key, (b, contentType))).void

  def get(key: String): IO[Option[(BlobMeta, Stream[IO, Byte])]] = get(key, None)

  override def get(key: String, range: Option[(Long, Option[Long])]): IO[Option[(BlobMeta, Stream[IO, Byte])]] = IO {
    Option(data.get(key)).flatMap { (b, ct) =>
      range match {
        case Some((from, _)) if from >= b.length => None
        case Some((from, to)) =>
          val end = to.getOrElse(b.length - 1L).min(b.length - 1L)
          val part = b.slice(from.toInt, end.toInt + 1)
          Some(BlobMeta(ct, part.length.toLong, b.length.toLong, Some((from, end))) -> Stream.emits(part.toIndexedSeq))
        case None => Some(BlobMeta(ct, b.length.toLong) -> Stream.emits(b.toIndexedSeq))
      }
    }
  }

  def delete(key: String): IO[Unit] = IO(data.remove(key)).void

  def copy(from: String, to: String): IO[Boolean] = IO(Option(data.get(from)).map(v => data.put(to, v)).isDefined)

  override def exists(key: String): IO[Boolean] = IO(data.containsKey(key))

  override def download(key: String, to: Path): IO[Boolean] = IO(Option(data.get(key))).flatMap {
    case Some((b, _)) => IO.blocking(java.nio.file.Files.write(to.toNioPath, b)).as(true)
    case None => IO.pure(false)
  }
}

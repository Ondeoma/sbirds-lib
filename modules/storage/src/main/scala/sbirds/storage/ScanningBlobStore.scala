package sbirds.storage

import cats.effect.*
import fs2.Stream
import fs2.io.file.Path
import sbirds.observe.Log
import sbirds.shared.{AppError, LibErrorCode}

/**
 * 保存する前にウイルスチェックを挟む BlobStore. ウイルスが見つかれば保存せず AppError（SBL-1101）にする.
 * clamd につながらないときは onFail に従う（Reject: SBL-9501 で断る. Allow: SBL-9502 をログに出して保存する）.
 * 読み出し・削除・複製はそのまま渡す（複製は、調べ済みの中身を写すだけなので調べない）.
 */
final class ScanningBlobStore(underlying: BlobStore, scanner: FileScanner, onFail: OnScanFail) extends BlobStore {

  def put(key: String, file: Path, contentType: String): IO[Unit] =
    ScanningBlobStore.check(scanner, onFail, file, key) *> underlying.put(key, file, contentType)

  def get(key: String): IO[Option[(BlobMeta, Stream[IO, Byte])]] = underlying.get(key)

  override def get(key: String, range: Option[(Long, Option[Long])]): IO[Option[(BlobMeta, Stream[IO, Byte])]] =
    underlying.get(key, range)

  def delete(key: String): IO[Unit] = underlying.delete(key)
  def copy(from: String, to: String): IO[Boolean] = underlying.copy(from, to)
  override def exists(key: String): IO[Boolean] = underlying.exists(key)
  override def download(key: String, to: Path): IO[Boolean] = underlying.download(key, to)
}

object ScanningBlobStore {

  /** 設定があれば包む（なければそのまま返す）. 各サービスの Main で `ScanningBlobStore.wrap(store, scanConfig)` とする. */
  def wrap(store: BlobStore, cfg: Option[ScanConfig]): BlobStore =
    cfg.fold(store)(c => new ScanningBlobStore(store, ClamdScanner(c), c.onFail))

  /**
   * ファイルを調べ、保存してよければ何もしない. BlobStore を通さずに保存するところでも使える.
   * what はログに出す名前（キーやファイル名）.
   */
  def check(scanner: FileScanner, onFail: OnScanFail, file: Path, what: String): IO[Unit] =
    decide(scanner.scan(file), onFail, what)

  /** バイト列の版（メールなど、メモリにあるもの）. */
  def check(scanner: FileScanner, onFail: OnScanFail, bytes: Array[Byte], what: String): IO[Unit] =
    decide(scanner.scan(bytes), onFail, what)

  private def decide(scan: IO[ScanResult], onFail: OnScanFail, what: String): IO[Unit] =
    scan.attempt.flatMap {
      case Right(ScanResult.Clean) => IO.unit
      case Right(ScanResult.Infected(name)) =>
        IO.raiseError(AppError(LibErrorCode.FileInfected, s"ウイルス（$name）が見つかりました"))
          .onError(_ => Log.warn(s"ウイルスが見つかったので保存しません: $what（$name）"))
      case Right(ScanResult.Skipped(reason)) => Log.info(s"ウイルスチェックをしませんでした: $what（$reason）")
      case Left(e) =>
        onFail match {
          case OnScanFail.Reject => IO.raiseError(AppError(LibErrorCode.ScanUnavailable, None, Some(e)))
          case OnScanFail.Allow => Log.report(LibErrorCode.ScanSkippedOnFailure, what, e)
        }
    }
}

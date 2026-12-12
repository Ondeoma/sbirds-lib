package sbirds.storage

import cats.effect.*
import fs2.io.file.Path

import java.io.{BufferedOutputStream, ByteArrayInputStream, DataOutputStream, IOException, InputStream}
import java.net.{InetSocketAddress, Socket}
import java.nio.charset.StandardCharsets
import scala.concurrent.duration.*
import scala.util.Using

/** ウイルスチェックの結果. */
enum ScanResult {
  case Clean

  /** ウイルスが見つかった（name はウイルスの名前）. */
  case Infected(name: String)

  /** 調べなかった（大きすぎるなど）. */
  case Skipped(reason: String)
}

/** ファイルのウイルスチェック. 調べられなかったとき（つながらないなど）は例外になる. */
trait FileScanner {
  def scan(file: Path): IO[ScanResult]
  def scan(bytes: Array[Byte]): IO[ScanResult]
}

/** clamd がつながらないとき・正しくない応答のとき. */
final class ScanException(message: String, cause: Throwable | Null = null) extends IOException(message, cause)

/**
 * ClamAV の clamd（INSTREAM）で調べる. ファイルは少しずつ送り、メモリに読み込まない.
 * maxBytes を超えるものは調べない（clamd の StreamMaxLength 以下にしておく）.
 */
final class ClamdScanner(host: String,
                         port: Int,
                         maxBytes: Long,
                         timeout: FiniteDuration = 2.minutes,
                         connectTimeout: FiniteDuration = 5.seconds)
  extends FileScanner {

  def scan(file: Path): IO[ScanResult] = IO.blocking {
    val size = java.nio.file.Files.size(file.toNioPath)
    if size > maxBytes then ClamdScanner.tooLarge(size, maxBytes)
    else Using.resource(java.nio.file.Files.newInputStream(file.toNioPath))(send)
  }

  def scan(bytes: Array[Byte]): IO[ScanResult] = IO.blocking {
    if bytes.length > maxBytes then ClamdScanner.tooLarge(bytes.length, maxBytes)
    else send(new ByteArrayInputStream(bytes))
  }

  private def send(in: InputStream): ScanResult = {
    val s = new Socket()
    try {
      try s.connect(new InetSocketAddress(host, port), connectTimeout.toMillis.toInt)
      catch { case e: IOException => throw new ScanException(s"clamd（$host:$port）につながりません", e) }
      s.setSoTimeout(timeout.toMillis.toInt)
      val out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream, ClamdScanner.Chunk + 4))
      // clamd が途中で切ったとき（StreamMaxLength を超えたなど）は、書き込みに失敗しても応答を読む
      val written =
        try {
          out.write("zINSTREAM\u0000".getBytes(StandardCharsets.US_ASCII))
          val buf = new Array[Byte](ClamdScanner.Chunk)
          var n = in.read(buf)
          while n >= 0 do {
            if n > 0 then { out.writeInt(n); out.write(buf, 0, n) }
            n = in.read(buf)
          }
          out.writeInt(0)
          out.flush()
          None
        } catch { case e: IOException => Some(e) }
      val reply =
        try new String(s.getInputStream.readAllBytes(), StandardCharsets.US_ASCII)
        catch {
          case e: IOException =>
            val hint = if written.isDefined then "（送る途中で切られました. clamd の StreamMaxLength を超えたかもしれません）" else ""
            throw new ScanException(s"clamd の応答を読めませんでした$hint", written.getOrElse(e))
        }
      ClamdScanner.parse(reply).getOrElse(throw new ScanException(
        s"clamd の応答が正しくありません: ${reply.replace("\u0000", "").trim.take(200)}",
        written.orNull
      ))
    } finally s.close()
  }
}

object ClamdScanner {
  private[storage] val Chunk = 64 * 1024

  def apply(cfg: ScanConfig): ClamdScanner = new ClamdScanner(cfg.host, cfg.port, cfg.maxBytes)

  private def tooLarge(size: Long, max: Long): ScanResult =
    ScanResult.Skipped(s"大きさ（$size バイト）が上限（$max バイト）を超える")

  /** INSTREAM の応答を読む（stream: OK / stream: 名前 FOUND / INSTREAM size limit exceeded. ERROR）. 分からなければ None. */
  def parse(reply: String): Option[ScanResult] = {
    val r = reply.replace("\u0000", "").trim
    if r.endsWith(" OK") then Some(ScanResult.Clean)
    else if r.endsWith(" FOUND") then Some(ScanResult.Infected(r.stripPrefix("stream:").stripSuffix("FOUND").trim))
    else if r.contains("size limit exceeded") then Some(ScanResult.Skipped("clamd の StreamMaxLength を超える"))
    else None
  }
}

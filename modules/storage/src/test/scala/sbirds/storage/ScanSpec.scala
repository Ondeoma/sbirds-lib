package sbirds.storage

import cats.effect.*
import fs2.io.file.Path
import munit.CatsEffectSuite
import sbirds.shared.{AppError, LibErrorCode}

import java.io.{DataInputStream, ByteArrayOutputStream}
import java.net.ServerSocket
import java.nio.charset.StandardCharsets

class ScanSpec extends CatsEffectSuite {

  // 本物のウイルスではない、検出の試験用の文字列（EICAR）
  private val Eicar = "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*"

  /** INSTREAM を受け取り、中身に EICAR があれば FOUND を返す偽の clamd. limit を超えたら size limit exceeded を返す. */
  private def fakeClamd(limit: Long = Long.MaxValue): Resource[IO, Int] =
    Resource.make(IO.blocking(new ServerSocket(0)))(s => IO.blocking(s.close())).evalMap { server =>
      val loop = IO.blocking {
        while !server.isClosed do {
          val c = scala.util.Try(server.accept()).toOption
          c.foreach { s =>
            try {
              val in = new DataInputStream(s.getInputStream)
              in.readNBytes("zINSTREAM\u0000".length)
              val body = new ByteArrayOutputStream()
              var n = in.readInt()
              var over = false
              while n > 0 do {
                val chunk = in.readNBytes(n)
                if body.size() + chunk.length > limit then over = true else body.write(chunk)
                n = in.readInt()
              }
              val text = new String(body.toByteArray, StandardCharsets.ISO_8859_1)
              val reply =
                if over then "INSTREAM size limit exceeded. ERROR"
                else if text.contains("EICAR-STANDARD-ANTIVIRUS-TEST-FILE") then "stream: Eicar-Test-Signature FOUND"
                else "stream: OK"
              s.getOutputStream.write((reply + "\u0000").getBytes(StandardCharsets.US_ASCII))
              s.getOutputStream.flush()
            } catch { case _: Exception => () }
            finally s.close()
          }
        }
      }
      // 閉じると accept が例外になって止まる（待たずに放す）
      loop.start.map(_ => server.getLocalPort)
    }

  /** 閉じたポート（つながらない clamd）. */
  private val closedPort: IO[Int] = IO.blocking { val s = new ServerSocket(0); val p = s.getLocalPort; s.close(); p }

  private def tempFile(content: Array[Byte]): IO[Path] = IO.blocking {
    val f = java.nio.file.Files.createTempFile("scan", ".bin")
    java.nio.file.Files.write(f, content)
    f.toFile.deleteOnExit()
    Path.fromNioPath(f)
  }

  private def bigBytes(n: Int): Array[Byte] = Array.fill(n)('a'.toByte)

  test("ClamdScanner: 何もなければ Clean、EICAR なら Infected（ファイル・バイト列）") {
    fakeClamd().use { port =>
      val sc = new ClamdScanner("127.0.0.1", port, 10L * 1024 * 1024)
      for {
        clean <- tempFile(bigBytes(200 * 1024)).flatMap(sc.scan)
        bad <- tempFile(Eicar.getBytes(StandardCharsets.US_ASCII)).flatMap(sc.scan)
        badBytes <- sc.scan(Eicar.getBytes(StandardCharsets.US_ASCII))
      } yield {
        assertEquals(clean, ScanResult.Clean)
        assertEquals(bad, ScanResult.Infected("Eicar-Test-Signature"))
        assertEquals(badBytes, ScanResult.Infected("Eicar-Test-Signature"))
      }
    }
  }

  test("ClamdScanner: maxBytes を超えるものは送らずに Skipped") {
    closedPort.flatMap { port =>
      // つながらない先でも、大きすぎれば送らないので例外にならない
      new ClamdScanner("127.0.0.1", port, 10).scan(bigBytes(11)).map(r => assert(r.isInstanceOf[ScanResult.Skipped]))
    }
  }

  test("ClamdScanner: clamd の StreamMaxLength を超えたと返されたら Skipped") {
    fakeClamd(limit = 100 * 1024).use { port =>
      tempFile(bigBytes(3 * 1024 * 1024)).flatMap(new ClamdScanner("127.0.0.1", port, Long.MaxValue).scan).map(r =>
        assert(r.isInstanceOf[ScanResult.Skipped], r)
      )
    }
  }

  test("ClamdScanner: つながらなければ ScanException") {
    closedPort.flatMap(port =>
      new ClamdScanner("127.0.0.1", port, 1024).scan(Array[Byte](1)).attempt.map(r =>
        assert(r.left.exists(_.isInstanceOf[ScanException]), r)
      )
    )
  }

  test("parse: clamd の応答") {
    assertEquals(ClamdScanner.parse("stream: OK\u0000"), Some(ScanResult.Clean))
    assertEquals(
      ClamdScanner.parse("stream: Win.Test.EICAR_HDB-1 FOUND\u0000"),
      Some(ScanResult.Infected("Win.Test.EICAR_HDB-1"))
    )
    assert(ClamdScanner.parse("INSTREAM size limit exceeded. ERROR").exists(_.isInstanceOf[ScanResult.Skipped]))
    assertEquals(ClamdScanner.parse("UNKNOWN COMMAND"), None)
  }

  test("ScanningBlobStore: きれいなものは保存し、ウイルスは SBL-1101 で断って保存しない") {
    fakeClamd().use { port =>
      val mem = new MemoryBlobStore
      val store = new ScanningBlobStore(mem, new ClamdScanner("127.0.0.1", port, 1024 * 1024), OnScanFail.Reject)
      for {
        ok <- tempFile("hello".getBytes).flatMap(store.put("ok", _, "text/plain"))
        bad <- tempFile(Eicar.getBytes(StandardCharsets.US_ASCII)).flatMap(store.put("bad", _, "text/plain")).attempt
      } yield {
        assertEquals(mem.keys, List("ok"))
        assertEquals(bad.left.toOption.collect { case e: AppError => e.code }, Some(LibErrorCode.FileInfected))
      }
    }
  }

  test("ScanningBlobStore: clamd につながらないとき、Reject は SBL-9501 で断り、Allow は保存する") {
    for {
      port <- closedPort
      mem = new MemoryBlobStore
      sc = new ClamdScanner("127.0.0.1", port, 1024)
      f <- tempFile("hello".getBytes)
      rejected <- new ScanningBlobStore(mem, sc, OnScanFail.Reject).put("r", f, "text/plain").attempt
      _ <- new ScanningBlobStore(mem, sc, OnScanFail.Allow).put("a", f, "text/plain")
    } yield {
      assertEquals(rejected.left.toOption.collect { case e: AppError => e.code }, Some(LibErrorCode.ScanUnavailable))
      assertEquals(mem.keys, List("a"))
    }
  }

  test("ScanningBlobStore.wrap: 設定がなければそのまま") {
    val mem = new MemoryBlobStore
    assert(ScanningBlobStore.wrap(mem, None) eq mem)
    assert(ScanningBlobStore.wrap(mem, Some(ScanConfig("h", 1, OnScanFail.Reject, 1))).isInstanceOf[ScanningBlobStore])
  }

  test("ScanConfig.fromEnv") {
    def env(kv: (String, String)*): String => Option[String] = kv.toMap.get
    assertEquals(ScanConfig.fromEnv(env()), Right(None))
    assertEquals(
      ScanConfig.fromEnv(env("CLAMAV" -> "clamd:3310")),
      Right(Some(ScanConfig("clamd", 3310, OnScanFail.Reject, 100L * 1024 * 1024)))
    )
    assertEquals(
      ScanConfig.fromEnv(env("CLAMAV" -> "127.0.0.1:3310", "CLAMAV_ON_FAIL" -> "allow", "CLAMAV_MAX_MB" -> "25")),
      Right(Some(ScanConfig("127.0.0.1", 3310, OnScanFail.Allow, 25L * 1024 * 1024)))
    )
    assertEquals(
      ScanConfig.fromEnv(env("CLAMAV" -> "h:1"), OnScanFail.Allow).map(_.map(_.onFail)),
      Right(Some(OnScanFail.Allow))
    )
    assert(ScanConfig.fromEnv(env("CLAMAV" -> "clamd")).isLeft)
    assert(ScanConfig.fromEnv(env("CLAMAV" -> "h:1", "CLAMAV_ON_FAIL" -> "maybe")).isLeft)
    assert(ScanConfig.fromEnv(env("CLAMAV" -> "h:1", "CLAMAV_MAX_MB" -> "0")).isLeft)
  }
}

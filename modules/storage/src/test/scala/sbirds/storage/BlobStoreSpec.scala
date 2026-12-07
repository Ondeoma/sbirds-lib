package sbirds.storage

import cats.effect.*
import cats.syntax.all.*
import fs2.Stream
import fs2.io.file.Path
import munit.CatsEffectSuite

class BlobStoreSpec extends CatsEffectSuite {

  test("contentRange: bytes 開始-終了/全体 を読む") {
    assertEquals(S3BlobStore.contentRange("bytes 0-99/1234"), Some((0L, 99L, 1234L)))
    assertEquals(S3BlobStore.contentRange(null), None)
    assertEquals(S3BlobStore.contentRange("bytes */1234"), None)
  }

  test("BlobMeta(ct, size): 全体を返すときの形") {
    assertEquals(BlobMeta("text/plain", 3), BlobMeta("text/plain", 3, 3, None))
  }

  test("範囲を扱えない保存先は、範囲を指定しても全体を返す") {
    val store = new BlobStore {
      def put(key: String, file: Path, contentType: String) = IO.unit
      def get(key: String) = IO.pure(Some(BlobMeta("text/plain", 3) -> Stream.emits("abc".getBytes.toSeq).covary[IO]))
      def delete(key: String) = IO.unit
      def copy(from: String, to: String) = IO.pure(false)
    }
    store.get("k", Some((1L, Some(1L)))).map(r => assertEquals(r.map(_._1.range), Some(None)))
  }

  test("exists・download の既定の実装: get で読む") {
    val store = new BlobStore {
      def put(key: String, file: Path, contentType: String) = IO.unit
      def get(key: String) =
        IO.pure(Option.when(key == "k")(BlobMeta("text/plain", 3) -> Stream.emits("abc".getBytes.toSeq).covary[IO]))
      def delete(key: String) = IO.unit
      def copy(from: String, to: String) = IO.pure(false)
    }
    val file = Path.fromNioPath(java.nio.file.Files.createTempFile("blob", ".bin"))
    for {
      yes <- store.exists("k")
      no <- store.exists("x")
      got <- store.download("k", file)
      missing <- store.download("x", file)
      body <- IO.blocking(new String(java.nio.file.Files.readAllBytes(file.toNioPath)))
      _ <- IO.blocking(java.nio.file.Files.deleteIfExists(file.toNioPath))
    } yield {
      assertEquals((yes, no, got, missing), (true, false, true, false))
      assertEquals(body, "abc")
    }
  }

  test("MemoryBlobStore: 置く・範囲で読む・複製・消す") {
    val store = new MemoryBlobStore
    val file = Path.fromNioPath(java.nio.file.Files.createTempFile("blob", ".bin"))
    def read(r: Option[(BlobMeta, Stream[IO, Byte])]) =
      r.traverse((m, body) => body.compile.to(Array).map(b => (m, new String(b))))
    for {
      _ <- IO.blocking(java.nio.file.Files.writeString(file.toNioPath, "abcdef"))
      _ <- store.put("k", file, "text/plain")
      all <- store.get("k").flatMap(read)
      part <- store.get("k", Some((1L, Some(2L)))).flatMap(read)
      tail <- store.get("k", Some((4L, None))).flatMap(read)
      outside <- store.get("k", Some((6L, None)))
      copied <- store.copy("k", "k2")
      notCopied <- store.copy("x", "y")
      _ <- store.delete("k")
      left <- store.exists("k")
      _ <- IO.blocking(java.nio.file.Files.deleteIfExists(file.toNioPath))
    } yield {
      assertEquals(all.map(_._2), Some("abcdef"))
      assertEquals(part, Some((BlobMeta("text/plain", 2, 6, Some((1L, 2L))), "bc")))
      assertEquals(tail.map(_._2), Some("ef"))
      assertEquals(outside, None)
      assertEquals((copied, notCopied, left), (true, false, false))
      assertEquals(store.keys, List("k2"))
      assertEquals(store.bytes("k2").map(new String(_)), Some("abcdef"))
    }
  }
}

package sbirds.http

import cats.effect.*
import fs2.io.file.Files
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.headers.`Content-Type`
import org.http4s.multipart.{Multiparts, Part}

/** アップロードの受け取り（一時ファイル・上限・ハッシュ・multipart・ファイル名の消毒）. */
class TempUploadSpec extends CatsEffectSuite {

  private def bytes(s: String) = fs2.Stream.emits(s.getBytes("UTF-8")).covary[IO]

  test("receive: 大きさとハッシュを渡し、上限を超えたら Left(max)") {
    for {
      ok <- TempUpload.receive(bytes("abc"), 3, List("SHA-256"))((p, n, hs) =>
        Files[IO].readAll(p).through(fs2.text.utf8.decode).compile.string.map((_, n, hs))
      )
      big <- TempUpload.receive(bytes("abcd"), 3)((_, _, _) => IO.unit)
    } yield {
      assertEquals(ok, Right(("abc", 3L, List("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"))))
      assertEquals(big, Left(3L))
    }
  }

  test("multipart: file の部分を受け取る・無い・大きすぎる・multipart でない") {
    def req(parts: Part[IO]*) =
      Multiparts.forSync[IO].flatMap(_.multipart(Vector(parts*))).map(mp =>
        Request[IO](Method.POST).withEntity(mp).putHeaders(mp.headers)
      )
    val file =
      Part.fileData[IO]("file", "a/b.txt", Entity.stream(bytes("hello")), `Content-Type`(MediaType.text.plain))
    for {
      r1 <- req(file).flatMap(TempUpload.multipart(_, 10)(u => IO.pure((u.name, u.contentType, u.size))))
      r2 <- req(Part.formData("x", "y")).flatMap(TempUpload.multipart(_, 10)(_ => IO.unit))
      r3 <- req(file).flatMap(TempUpload.multipart(_, 3)(_ => IO.unit))
      r4 <- TempUpload.multipart(Request[IO](Method.POST).withEntity("x"), 10)(_ => IO.unit)
    } yield {
      assertEquals(r1, Right(("a_b.txt", "text/plain", 5L)))
      assertEquals(r2, Left(TempUpload.Failure.Missing))
      assertEquals(r3, Left(TempUpload.Failure.TooLarge(3)))
      assertEquals(r4, Left(TempUpload.Failure.NotMultipart))
    }
  }

  test("fileName: 区切り・制御文字・向きを変える文字を _ に、空なら fallback") {
    assertEquals(TempUpload.fileName(Some(" ..\\a/b\r\n\u202Ecod.exe ")), ".._a_b___cod.exe")
    assertEquals(TempUpload.fileName(Some("a\u0000b\tc")), "a_b_c")
    assertEquals(TempUpload.fileName(Some("  ")), "file")
    assertEquals(TempUpload.fileName(None, "x"), "x")
    assertEquals(TempUpload.fileName(Some("あ" * 300)).length, 200)
  }
}

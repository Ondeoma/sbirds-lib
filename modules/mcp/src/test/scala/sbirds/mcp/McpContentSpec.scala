package sbirds.mcp

import cats.effect.*
import io.circe.Json
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.dsl.io.*
import org.http4s.headers.{`Content-Type`, Authorization}
import org.http4s.implicits.*

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.imageio.ImageIO

/** 添付ファイルを、連携先が読める MCP の content にする（画像・文字・そのほか）. 添付を GET で読む. */
class McpContentSpec extends CatsEffectSuite {

  private def png(w: Int, h: Int, noise: Boolean = false): Array[Byte] = {
    val img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val r = new scala.util.Random(1)
    if noise then for (x <- 0 until w; y <- 0 until h) img.setRGB(x, y, r.nextInt())
    val o = new ByteArrayOutputStream()
    ImageIO.write(img, "png", o)
    o.toByteArray
  }

  private def kinds(cs: List[Json]) = cs.map(_.hcursor.get[String]("type").getOrElse(""))

  test("画像: 小さい画像はそのまま image で返す") {
    val bs = png(10, 10)
    val cs = McpContent.file(McpCaller.FileData("a.png", "image/png", bs), "u")
    assertEquals(kinds(cs), List("text", "image"))
    assertEquals(cs(1).hcursor.get[String]("mimeType").toOption, Some("image/png"))
    assert(Base64.getDecoder.decode(cs(1).hcursor.get[String]("data").toOption.get).sameElements(bs))
  }

  test("画像: 大きい画像は、長い辺を縮め、上限に収める（写真のような PNG は JPEG に）") {
    val bs = png(2400, 1800, noise = true)
    assert(bs.length > McpContent.MaxImageBytes)
    val cs = McpContent.file(McpCaller.FileData("big.png", "image/png", bs), "u")
    assertEquals(kinds(cs), List("text", "image"))
    val out = Base64.getDecoder.decode(cs(1).hcursor.get[String]("data").toOption.get)
    assert(out.length <= McpContent.MaxImageBytes)
    val img = ImageIO.read(new java.io.ByteArrayInputStream(out))
    assertEquals(math.max(img.getWidth, img.getHeight), McpContent.MaxImageSide)
    assert(cs.head.hcursor.get[String]("text").toOption.get.contains("縮めました"))
  }

  test("画像: 画素が多すぎるものは、広げずに断る（ファイルは小さくても、広げると大きなメモリを使う）") {
    // 1x1 の PNG の IHDR の幅・高さ（と CRC）を書き換えて、60000x60000 と名乗らせる
    val bs = png(1, 1)
    val b = java.nio.ByteBuffer.wrap(bs)
    b.putInt(16, 60000).putInt(20, 60000)
    val crc = new java.util.zip.CRC32()
    crc.update(bs, 12, 17)
    b.putInt(29, crc.getValue.toInt)
    assertEquals(McpContent.fitImage(bs, "image/png"), None)
  }

  test("文字: 配信の種類が octet-stream でも、拡張子で文字のファイルとみなし、本文を text で返す") {
    val cs = McpContent.file(
      McpCaller.FileData("メモ.md", "application/octet-stream", "# 見出し\n本文".getBytes(StandardCharsets.UTF_8)),
      "u"
    )
    assertEquals(kinds(cs), List("text", "text"))
    assertEquals(cs(1).hcursor.get[String]("text").toOption, Some("# 見出し\n本文"))
  }

  test("そのほか（PDF・UTF-8 で読めない文字）: 埋め込みのリソース（blob）で返す") {
    val pdf =
      McpContent.file(McpCaller.FileData("a.pdf", "application/pdf", Array[Byte](1, 2, 3)), "https://x/api/files/1")
    assertEquals(kinds(pdf), List("text", "resource"))
    assertEquals(pdf(1).hcursor.downField("resource").get[String]("mimeType").toOption, Some("application/pdf"))
    assertEquals(pdf(1).hcursor.downField("resource").get[String]("uri").toOption, Some("https://x/api/files/1"))
    val sjis = McpContent.file(McpCaller.FileData("a.csv", "text/csv", Array[Byte](0x82.toByte, 0xa0.toByte)), "u")
    assertEquals(kinds(sjis), List("text", "resource"))
  }

  test("読む: Content-Disposition の filename*（UTF-8）の名前と種類で受け取る. 失敗はエラーの文") {
    val api = HttpRoutes.of[IO] {
      case GET -> Root / "api" / "files" / "1" =>
        IO.pure(Response[IO](Status.Ok).withEntity("こんにちは")(using EntityEncoder.stringEncoder)).map(
          _.withContentType(`Content-Type`(MediaType.text.plain)).putHeaders(
            "Content-Disposition" -> "inline; filename=\"___.txt\"; filename*=UTF-8''%E6%97%A5%E5%A0%B1.txt"
          )
        )
      case GET -> Root / "api" / "files" / "2" => NotFound(Json.obj("error" -> Json.fromString("ファイルがありません")))
    }
    val call = new McpCaller(api, Authorization(Credentials.Token(AuthScheme.Bearer, "k")))
    for {
      ok <- call.download(uri"/api/files/1")
      _ = assertEquals(
        ok.map(f => (f.name, f.contentType, new String(f.bytes, "UTF-8"))),
        Right(("日報.txt", "text/plain", "こんにちは"))
      )
      ng <- call.download(uri"/api/files/2")
      _ = assertEquals(ng.map(_.name), Left("404 ファイルがありません"))
      big <- call.download(uri"/api/files/1", maxBytes = 3)
      _ = assert(big.left.exists(_.contains("大きすぎます")), big)
    } yield ()
  }
}

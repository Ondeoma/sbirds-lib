package sbirds.mcp

import cats.effect.IO
import io.circe.Json
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.dsl.io.*
import org.http4s.headers.Authorization
import org.http4s.multipart.Multipart

import java.nio.charset.StandardCharsets.UTF_8
import java.util.Base64

/** ツールでファイルを受け取って、REST の添付の受け取りに multipart で渡す. */
class McpCallerSpec extends CatsEffectSuite {

  private val b64 = Base64.getEncoder.encodeToString("こんにちは".getBytes(UTF_8))

  test("fileData: base64・data: URL・改行入り・名前のパスを除く・種類の決め方") {
    val a = McpCaller.fileData("a.txt", b64).toOption.get
    assertEquals((a.name, a.contentType, new String(a.bytes, UTF_8)), ("a.txt", "application/octet-stream", "こんにちは"))
    val b = McpCaller.fileData("../x/画面.png", s"data:image/png;base64,${b64.grouped(4).mkString("\n")}").toOption.get
    assertEquals((b.name, b.contentType, new String(b.bytes, UTF_8)), ("画面.png", "image/png", "こんにちは"))
    assertEquals(
      McpCaller.fileData("c\\d.pdf", b64, Some("application/pdf")).map(f => (f.name, f.contentType)),
      Right(("d.pdf", "application/pdf"))
    )
  }

  test("fileData: 空・読めない・大きすぎる（デコードの前に長さで弾く）") {
    assert(McpCaller.fileData("a", "  ").isLeft)
    assert(McpCaller.fileData("a", "***").isLeft)
    assert(McpCaller.fileData("a", Base64.getEncoder.encodeToString(Array.fill(11)(1.toByte)), maxBytes = 10).isLeft)
    assert(McpCaller.fileData("a", "A" * 100000, maxBytes = 10).left.exists(_.contains("大きすぎます")))
  }

  test("upload: multipart の file で、呼び出し元の Authorization を付けて送る") {
    val api = HttpRoutes.of[IO] {
      case req @ POST -> Root / "api" / "files" =>
        req.as[Multipart[IO]].flatMap { mp =>
          val part = mp.parts.find(_.name.contains("file")).get
          part.body.compile.to(Array).flatMap(bs =>
            Created(Json.obj(
              "name" -> Json.fromString(sbirds.http.TempUpload.partFileName(part).getOrElse("")),
              "type" -> Json.fromString(part.contentType.map(c =>
                s"${c.mediaType.mainType}/${c.mediaType.subType}"
              ).getOrElse("")),
              "text" -> Json.fromString(new String(bs, UTF_8)),
              "auth" -> Json.fromBoolean(req.headers.get[Authorization].isDefined)
            ))
          )
        }
    }
    val call = new McpCaller(api, Authorization(Credentials.Token(AuthScheme.Bearer, "k")))
    val f = McpCaller.fileData("画面.png", b64, Some("image/png")).toOption.get
    call.upload(McpCaller.path("api", "files"), f).map(r =>
      assertEquals(
        r,
        Right(Json.obj(
          "name" -> Json.fromString("画面.png"),
          "type" -> Json.fromString("image/png"),
          "text" -> Json.fromString("こんにちは"),
          "auth" -> Json.fromBoolean(true)
        ))
      )
    )
  }
}

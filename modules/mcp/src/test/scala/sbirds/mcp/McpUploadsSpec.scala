package sbirds.mcp

import cats.effect.IO
import io.circe.Json
import io.circe.syntax.*
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.dsl.io.*
import org.http4s.headers.Authorization
import org.http4s.implicits.*
import org.http4s.multipart.Multipart

import java.nio.charset.StandardCharsets.UTF_8
import java.util.Base64
import scala.concurrent.duration.*

/** ファイルを上げるツール: base64 と、券（X-Upload-Ticket）で受ける口. */
class McpUploadsSpec extends CatsEffectSuite {

  private def authOf(req: Request[IO]) = req.headers.get[Authorization].map(_.credentials.renderString).getOrElse("")

  private val api = HttpRoutes.of[IO] {
    case req @ POST -> Root / "api" / "files" =>
      req.as[Multipart[IO]].flatMap { mp =>
        val part = mp.parts.find(_.name.contains("file")).get
        part.body.compile.to(Array).flatMap(bs =>
          Created(Json.obj(
            "name" -> sbirds.http.TempUpload.partFileName(part).asJson,
            "type" -> part.contentType.map(_.mediaType.show).asJson,
            "text" -> new String(bs, UTF_8).asJson,
            "auth" -> authOf(req).asJson
          ))
        )
      }
    case req @ PUT -> Root / "api" / "raw" =>
      req.bodyText.compile.string.flatMap(t =>
        Ok(Json.obj("text" -> t.asJson, "type" -> req.contentType.map(_.mediaType.show).asJson))
      )
    case POST -> Root / "api" / "denied" => Forbidden(Json.obj("error" -> "権限がありません".asJson))
  }
  extension (m: MediaType) private def show = s"${m.mainType}/${m.subType}"

  // 試験用の「暗号」（逆順の base64）
  private val keys = McpUploads.Keys(
    s => Base64.getEncoder.encodeToString(s.getBytes(UTF_8)).reverse,
    s => scala.util.Try(new String(Base64.getDecoder.decode(s.reverse), UTF_8)).toOption
  )
  private val auth = Authorization(Credentials.Token(AuthScheme.Bearer, "key1"))
  private val call = new McpCaller(api, auth)
  private def uploads(ttl: FiniteDuration = 1.minute) =
    new McpUploads(api, "https://x.example.com/mcp/uploads", keys, 100, ttl = ttl)((_, j) => j.noSpaces)
  private val files = McpUploads.Target(uri"/api/files")

  private def args(kv: (String, String)*) = Json.obj(kv.map((k, v) => k -> v.asJson)*).hcursor
  private def ticketIn(s: String) = "X-Upload-Ticket: ([^']+)'".r.findFirstMatchIn(s).get.group(1)
  private def put(u: McpUploads, ticket: String, body: String): IO[(Status, String)] =
    u.routes.orNotFound.run(
      Request[IO](Method.PUT, uri"/mcp/uploads").withEntity(body)(using EntityEncoder.stringEncoder)
        .putHeaders(Header.Raw(McpUploads.TicketHeader, ticket))
    ).flatMap(r => r.bodyText.compile.string.map((r.status, _)))

  test("data があれば、その場で上げる") {
    val b64 = Base64.getEncoder.encodeToString("こんにちは".getBytes(UTF_8))
    uploads().run(call, args("name" -> "メモ.txt", "data" -> b64, "contentType" -> "text/plain"), files).map { r =>
      val j = io.circe.parser.parse(r.toOption.get).toOption.get.hcursor
      assertEquals(j.get[String]("name"), Right("メモ.txt"))
      assertEquals(j.get[String]("text"), Right("こんにちは"))
    }
  }

  test("data を省くと券を返し、その券で、呼び出し元の Authorization・決めた名前と種類で上がる") {
    val u = uploads()
    for {
      r <- u.run(call, args("name" -> "../図/画面.png"), files)
      text = r.toOption.get
      _ = assert(text.contains("https://x.example.com/mcp/uploads"), text)
      _ = assert(!text.contains("key1"), "キーをそのまま見せない")
      (st, out) <- put(u, ticketIn(text), "中身")
      _ = assertEquals(st, Status.Created, out)
      j = io.circe.parser.parse(out).toOption.get.hcursor
      _ = assertEquals(j.get[String]("name"), Right("画面.png"))
      _ = assertEquals(j.get[String]("type"), Right("image/png"))
      _ = assertEquals(j.get[String]("text"), Right("中身"))
      _ = assertEquals(j.get[String]("auth"), Right("Bearer key1"))
    } yield ()
  }

  test("raw: 本文がファイルの中身そのものの API に送る") {
    val u = uploads()
    for {
      r <- u.run(call, args("name" -> "a.pdf"), McpUploads.Target.raw(uri"/api/raw"))
      (st, out) <- put(u, ticketIn(r.toOption.get), "PDF")
      _ = assertEquals(st, Status.Created, out)
      _ = assertEquals(out.trim, """{"text":"PDF","type":"application/pdf"}""")
    } yield ()
  }

  test("券が無い・壊れている・期限切れは 403、大きすぎれば 413、REST の失敗はその番号") {
    val u = uploads()
    val old = uploads(ttl = 0.seconds)
    for {
      none <- u.routes.orNotFound.run(Request[IO](Method.PUT, uri"/mcp/uploads"))
      _ = assertEquals(none.status, Status.Forbidden)
      broken <- put(u, "xxx", "a")
      _ = assertEquals(broken._1, Status.Forbidden)
      e <- old.run(call, args("name" -> "a.txt"), files)
      expired <- put(old, ticketIn(e.toOption.get), "a")
      _ = assertEquals(expired._1, Status.Forbidden)
      ok <- u.run(call, args("name" -> "a.txt"), files).map(r => ticketIn(r.toOption.get))
      big <- put(u, ok, "a" * 101)
      _ = assertEquals(big._1, Status.PayloadTooLarge)
      // Content-Length がなくても、読みながら数えて止める
      chunked <- u.routes.orNotFound.run(
        Request[IO](Method.PUT, uri"/mcp/uploads")
          .withBodyStream(fs2.Stream.emits(Array.fill(101)(1.toByte)).chunkLimit(10).unchunks.covary[IO])
          .putHeaders(Header.Raw(McpUploads.TicketHeader, ok))
      )
      _ = assertEquals(chunked.status, Status.PayloadTooLarge)
      d <- u.run(call, args("name" -> "a.txt"), McpUploads.Target(uri"/api/denied")).map(r => ticketIn(r.toOption.get))
      denied <- put(u, d, "a")
      _ = assertEquals(denied._1, Status.Forbidden)
      _ = assert(denied._2.contains("権限がありません"), denied._2)
    } yield ()
  }

  test("markdown: 画像とほかのファイル. 名前の角括弧は全角にする") {
    assertEquals(McpUploads.markdown("a.png", "/f/1", "image/png"), "![a.png](/f/1)")
    assertEquals(McpUploads.markdown("a[1].pdf", "/f/1", "application/pdf"), "[a［1］.pdf](/f/1)")
  }
}

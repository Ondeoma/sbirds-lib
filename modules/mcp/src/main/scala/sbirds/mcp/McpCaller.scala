package sbirds.mcp

import cats.effect.IO
import io.circe.{Decoder, Json}
import io.circe.parser.parse
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.headers.{`Content-Disposition`, `Content-Type`, Authorization}
import org.http4s.multipart.{Multiparts, Part}

import java.util.Base64

import scala.concurrent.duration.FiniteDuration

/**
 * ツールから REST API を内部で呼ぶ（HTTP は通らず、api の Routes をそのまま動かす）.
 * 呼び出し元の Authorization（API キー）をそのまま付けるので、権限・スコープ・監査は REST API と同じになる.
 * 結果は Right が応答の JSON（本文がなければ null、JSON でなければ文字列）、Left が「404 見つかりません」「403 <error の文>」の形の文.
 *
 * @param headers 内部の呼び出しに足すヘッダー（"X-Stui-Mcp" -> "1" など. REST 側が MCP からの呼び出しを見分ける）.
 * @param timeout 終わらない応答（SSE など）でツールが返らなくならないよう区切る時間.
 * @param build   要求の組み立て（既定は JSON の本文. 文字列をそのまま本文にするサービスは差し替える）.
 */
final class McpCaller(api: HttpRoutes[IO],
                      val auth: Authorization,
                      headers: List[(String, String)] = Nil,
                      timeout: Option[FiniteDuration] = None,
                      build: (Method, Uri, Option[Json]) => Request[IO] = McpCaller.jsonRequest) {

  def apply(method: Method, uri: Uri, body: Option[Json] = None): IO[Either[String, Json]] =
    run(build(method, uri, body))

  /**
   * ファイルを multipart/form-data の field で POST する（ツールが base64 で受け取った添付を、REST の添付の受け取りに渡す.
   * 大きさの上限・権限・監査は REST の側のまま）.
   */
  def upload(uri: Uri, file: McpCaller.FileData, field: String = "file"): IO[Either[String, Json]] =
    uploadStream(uri, file.name, file.contentType, Entity.strict(scodec.bits.ByteVector(file.bytes)), field)

  /** upload の、中身をメモリに溜めずに流す版（McpUploads で受けた大きなファイル用）. */
  def uploadStream(uri: Uri, name: String, contentType: String, body: Entity[IO], field: String = "file")
    : IO[Either[String, Json]] =
    Multiparts.forSync[IO].flatMap(mps =>
      mps
        .multipart(Vector(McpCaller.filePart(field, name, contentType, body)))
        .flatMap(mp => run(Request[IO](Method.POST, uri).withEntity(mp).putHeaders(mp.headers)))
    )

  /** 本文がファイルの中身そのものの API（PUT /api/files/{id}/upload?name=… など）に送る. */
  def putStream(uri: Uri, contentType: String, body: Entity[IO]): IO[Either[String, Json]] =
    run(Request[IO](Method.PUT, uri, entity = body).putHeaders(McpCaller.contentTypeOf(contentType)))

  /**
   * ファイルを GET で読む（添付の配信など）. 名前は Content-Disposition の filename*・filename、無ければ URL の最後の部分.
   * maxBytes を超えるものは読まずに Left. 失敗は apply と同じ「404 見つかりません」などの文.
   */
  def download(uri: Uri,
               maxBytes: Long = McpCaller.DefaultMaxFileBytes.toLong): IO[Either[String, McpCaller.FileData]] = {
    val req = build(Method.GET, uri, None).putHeaders(auth).putHeaders(headers.map(Header.ToRaw.keyValuesToRaw)*)
    val run = api.run(req).value.flatMap {
      case None => IO.pure(Left("404 見つかりません"))
      case Some(r) if !r.status.isSuccess =>
        r.bodyText.compile.string.map { s =>
          val j = parse(s).toOption
          Left(s"${r.status.code} ${j.flatMap(_.hcursor.get[String]("error").toOption).getOrElse(r.status.reason)}")
        }
      case Some(r) if r.contentLength.exists(_ > maxBytes) =>
        IO.pure(Left(s"ファイルが大きすぎます（上限 ${maxBytes / 1024 / 1024}MB）"))
      case Some(r) =>
        r.body.take(maxBytes + 1).compile.to(Array).map { bs =>
          if bs.length > maxBytes then Left(s"ファイルが大きすぎます（上限 ${maxBytes / 1024 / 1024}MB）")
          else {
            val ct = r.headers.get[`Content-Type`].fold("application/octet-stream")(t =>
              s"${t.mediaType.mainType}/${t.mediaType.subType}"
            )
            Right(McpCaller.FileData(McpCaller.fileName(r, uri), ct, bs))
          }
        }
    }
    timeout.fold(run)(t => run.timeoutTo(t, IO.pure(Left("時間内に応答がありませんでした"))))
  }

  private def run(req0: Request[IO]): IO[Either[String, Json]] = {
    val req = req0.putHeaders(auth).putHeaders(headers.map(Header.ToRaw.keyValuesToRaw)*)
    val run = api.run(req).value.flatMap {
      case None => IO.pure(Left("404 見つかりません"))
      case Some(r) =>
        r.bodyText.compile.string.map { s =>
          val j = if s.isEmpty then Json.Null else parse(s).getOrElse(Json.fromString(s))
          if r.status.isSuccess then Right(j)
          else Left(s"${r.status.code} ${j.hcursor.get[String]("error").getOrElse(r.status.reason)}")
        }
    }
    timeout.fold(run)(t => run.timeoutTo(t, IO.pure(Left("時間内に応答がありませんでした"))))
  }

  /** 応答を型に読む. */
  def as[A: Decoder](method: Method, uri: Uri, body: Option[Json] = None): IO[Either[String, A]] =
    apply(method, uri, body).map(_.flatMap(_.as[A].left.map(e => s"応答を読めません: ${e.getMessage}")))
}

object McpCaller {

  /**
   * multipart のファイルの部分. 名前は filename*（RFC 5987 の UTF-8）で送る（filename にそのまま入れると、日本語の名前が ? に化ける）.
   * filename には ASCII にした名前も入れる（filename* を読まない受け手向け）.
   */
  def filePart(field: String, name: String, contentType: String, body: Entity[IO]): Part[IO] = {
    import org.typelevel.ci.*
    val ascii = name.map(c => if c >= 0x20 && c < 0x7f && c != '"' && c != '\\' then c else '_')
    Part[IO](
      Headers(
        `Content-Disposition`("form-data", Map(ci"name" -> field, ci"filename" -> ascii, ci"filename*" -> name)),
        contentTypeOf(contentType)
      ),
      body
    )
  }

  private def contentTypeOf(s: String): `Content-Type` =
    `Content-Type`(MediaType.parse(s).getOrElse(MediaType.application.`octet-stream`))

  /** 応答のファイルの名前（Content-Disposition の filename*（UTF-8）・filename. 無ければ URL の最後の部分）. */
  def fileName(r: Response[IO], uri: Uri): String = {
    val cd = r.headers.get(org.typelevel.ci.CIString("Content-Disposition")).map(_.head.value).getOrElse("")
    val star = "(?i)filename\\*\\s*=\\s*UTF-8''([^;]+)".r.findFirstMatchIn(cd).flatMap(m =>
      scala.util.Try(java.net.URLDecoder.decode(m.group(1).trim.replace("+", "%2B"), "UTF-8")).toOption
    )
    val plain = "(?i)filename\\s*=\\s*\"([^\"]*)\"".r.findFirstMatchIn(cd).map(_.group(1))
    star.orElse(plain).filter(_.trim.nonEmpty)
      .orElse(uri.path.segments.lastOption.map(_.decoded()))
      .getOrElse("file")
  }

  /** ツールで受け取ったファイル（名前・種類・中身）. */
  final case class FileData(name: String, contentType: String, bytes: Array[Byte])

  /** ツールでファイルを受け取るときの base64 の大きさの既定の上限（中身は Claude などの文脈を通るので、大きなファイルは向かない）. */
  val DefaultMaxFileBytes: Int = 10 * 1024 * 1024

  /** ファイルを受け取るツールのあるサービスの MCP の本文の上限（base64 で 4/3 倍になる分と、ほかの引数の分. McpServer.Settings.maxBodyBytes に渡す）. */
  val MaxBodyBytesWithFiles: Long = DefaultMaxFileBytes.toLong * 4 / 3 + 1024L * 1024

  /**
   * ツールの引数のファイルを読む. data は base64（`data:<種類>;base64,…` の形でもよい. 改行・空白は無視）.
   * 種類は contentType、無ければ data: の種類、それも無ければ application/octet-stream. 名前のパスの部分は除く.
   * 読めない・空・maxBytes を超えるなら Left（デコードの前に長さで弾く）.
   */
  def fileData(name: String, data: String, contentType: Option[String] = None, maxBytes: Int = DefaultMaxFileBytes)
    : Either[String, FileData] = {
    val (dataType, b64) = data.trim match {
      case d if d.startsWith("data:") && d.contains(",") =>
        val (h, body) = d.splitAt(d.indexOf(','))
        (Some(h.drop(5).takeWhile(_ != ';')).filter(_.nonEmpty), body.drop(1))
      case d => (None, d)
    }
    val clean = b64.filterNot(_.isWhitespace)
    val ct = contentType.map(_.trim).filter(_.nonEmpty).orElse(dataType).getOrElse("application/octet-stream")
    if clean.isEmpty then Left("ファイルの中身（base64）が空です")
    else if clean.length.toLong * 3 / 4 > maxBytes + 2 then Left(s"ファイルが大きすぎます（上限 ${maxBytes / 1024 / 1024}MB）")
    else
      scala.util.Try(
        Base64.getDecoder.decode(clean)
      ).orElse(scala.util.Try(Base64.getUrlDecoder.decode(clean))).toOption match {
        case None => Left("ファイルの中身を base64 として読めません")
        case Some(bs) if bs.isEmpty => Left("ファイルの中身（base64）が空です")
        case Some(bs) if bs.length > maxBytes => Left(s"ファイルが大きすぎます（上限 ${maxBytes / 1024 / 1024}MB）")
        case Some(bs) => Right(FileData(baseName(name), ct, bs))
      }
  }

  /** ファイル名（パスの部分と制御文字を除く. 空なら file）. */
  def baseName(name: String): String =
    name.split("[/\\\\]").lastOption.map(_.filterNot(_.isControl).trim).filter(_.nonEmpty).getOrElse("file")

  def jsonRequest(method: Method, uri: Uri, body: Option[Json]): Request[IO] = {
    val req = Request[IO](method, uri)
    body.fold(req)(req.withEntity(_))
  }

  /** パスの区切りごとにエンコードした Uri（/api/tasks/{id} など）. */
  def path(segments: String*): Uri =
    Uri(path = Uri.Path(segments.toVector.map(Uri.Path.Segment(_)), absolute = true))
}

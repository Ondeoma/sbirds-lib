package sbirds.mcp

import io.circe.Json
import io.circe.syntax.*

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.{ByteArrayInputStream, ByteArrayOutputStream}
import java.nio.charset.{CharacterCodingException, CodingErrorAction, StandardCharsets}
import java.nio.ByteBuffer
import java.util.Base64
import javax.imageio.{ImageIO, ImageReader}

/**
 * ツールの結果の中身（MCP の content の要素）. 文字（text）のほか、添付ファイルを連携先（Claude など）が読める形にする.
 * 画像は image、文字のファイルは text、それ以外（PDF など）は埋め込みのリソース（resource の blob）で返す.
 * 大きな画像は縮めて JPEG・PNG にする（連携先が受け取れる大きさに収める）.
 */
object McpContent {

  def text(t: String): Json = Json.obj("type" -> "text".asJson, "text" -> t.asJson)

  private val Uuid = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}".r

  /** 添付の ID（UUID）. ID そのものか、本文に書かれた URL（…/api/files/<ID>/名前 など）から最初の UUID を取り出す. */
  def uuidIn(s: String): Option[String] = Uuid.findFirstIn(s).map(_.toLowerCase)

  /** 連携先がそのまま見られる画像の種類. */
  val ImageTypes: Set[String] = Set("image/png", "image/jpeg", "image/gif", "image/webp")

  /** 画像を渡すときの上限（元の大きさ. base64 で 4/3 倍になる）と、縮めるときの長い辺の画素数. */
  val MaxImageBytes: Int = 3 * 1024 * 1024
  val MaxImageSide: Int = 1568

  /** 開く画像の画素数の上限（小さなファイルでも、広げると大きなメモリを使う画像がある）. */
  val MaxImagePixels: Long = 100_000_000L

  /** 文字のファイルとして渡す上限（文字数. 超えた分は省く）と、そのほかのファイルを埋め込む上限（バイト）. */
  val MaxTextChars: Int = 200_000
  val MaxBlobBytes: Int = 10 * 1024 * 1024

  /** 拡張子から文字のファイルとみなす（配信の種類が application/octet-stream のとき）. */
  private val TextExts = Set(
    "txt",
    "md",
    "markdown",
    "csv",
    "tsv",
    "json",
    "xml",
    "yaml",
    "yml",
    "log",
    "ini",
    "toml",
    "conf",
    "sql",
    "html",
    "htm",
    "css",
    "js",
    "ts",
    "scala",
    "java",
    "py",
    "rb",
    "go",
    "rs",
    "sh",
    "kt",
    "swift",
    "c",
    "h",
    "cpp",
    "properties"
  )
  private val ExtTypes = Map(
    "png" -> "image/png",
    "jpg" -> "image/jpeg",
    "jpeg" -> "image/jpeg",
    "gif" -> "image/gif",
    "webp" -> "image/webp",
    "svg" -> "image/svg+xml",
    "pdf" -> "application/pdf",
    "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
  )

  private def ext(name: String): String = name.reverse.takeWhile(_ != '.').reverse.toLowerCase

  /** 配信の種類が分からない（octet-stream など）ときは、名前の拡張子から決める. */
  def typeOf(name: String, contentType: String): String = {
    val ct = contentType.takeWhile(_ != ';').trim.toLowerCase
    if ct.nonEmpty && ct != "application/octet-stream" then ct
    else ExtTypes.getOrElse(ext(name), if TextExts(ext(name)) then "text/plain" else "application/octet-stream")
  }

  private def isText(ct: String, name: String): Boolean =
    ct.startsWith("text/") || ct == "image/svg+xml" || TextExts(ext(name)) ||
      Set("application/json", "application/xml", "application/yaml", "application/x-yaml", "application/javascript")(ct)

  /** UTF-8 として読めれば、その文字（読めなければ None. 文字のファイルでないものを文字として渡さない）. */
  private def utf8(bs: Array[Byte]): Option[String] =
    try {
      Some(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bs)).toString)
    } catch { case _: CharacterCodingException => None }

  private def size(n: Long): String =
    if n < 1024 then s"${n}B" else if n < 1024 * 1024 then f"${n / 1024.0}%.1fKB" else f"${n / 1024.0 / 1024.0}%.1fMB"

  /**
   * 添付ファイルを content にする. 先頭に、名前・種類・大きさの文を置く. uri は埋め込みのリソースの識別（例: 添付の URL）.
   * 画像は大きければ縮める（縮められない種類・壊れた画像は、文だけを返す）.
   */
  def file(f: McpCaller.FileData, uri: String): List[Json] = {
    val ct = typeOf(f.name, f.contentType)
    val head = s"${f.name}（${ct}・${size(f.bytes.length.toLong)}）"
    def b64(bs: Array[Byte]) = Base64.getEncoder.encodeToString(bs)
    if ImageTypes(ct) then
      fitImage(f.bytes, ct) match {
        case Some((bs, t)) =>
          val note = if bs.length == f.bytes.length then "" else s"（大きいので縮めました: ${size(bs.length.toLong)}）"
          List(text(head + note), Json.obj("type" -> "image".asJson, "data" -> b64(bs).asJson, "mimeType" -> t.asJson))
        case None => List(text(s"$head\n画像が大きすぎるか、読めないため、中身は渡せません。"))
      }
    else if isText(ct, f.name) then
      utf8(f.bytes) match {
        case Some(t) =>
          val cut = if t.length > MaxTextChars then t.take(MaxTextChars) + s"\n…（長いので ${MaxTextChars} 文字で省きました）" else t
          List(text(head), text(cut))
        case None => blob(f, ct, uri, head)
      }
    else blob(f, ct, uri, head)
  }

  private def blob(f: McpCaller.FileData, ct: String, uri: String, head: String): List[Json] =
    if f.bytes.length > MaxBlobBytes then List(text(s"$head\nファイルが大きすぎるため、中身は渡せません（上限 ${size(MaxBlobBytes.toLong)}）。"))
    else
      List(
        text(head),
        Json.obj(
          "type" -> "resource".asJson,
          "resource" -> Json.obj(
            "uri" -> uri.asJson,
            "mimeType" -> ct.asJson,
            "blob" -> Base64.getEncoder.encodeToString(f.bytes).asJson
          )
        )
      )

  /** 画像の読み手で読む（種類が分からなければ None）. */
  private def reading[A](bs: Array[Byte])(f: ImageReader => A): Option[A] = {
    val in = ImageIO.createImageInputStream(new ByteArrayInputStream(bs))
    try {
      val rs = ImageIO.getImageReaders(in)
      Option.when(rs.hasNext)(rs.next()).map { r =>
        try { r.setInput(in, true, true); f(r) }
        finally r.dispose()
      }
    } finally in.close()
  }

  /** 画像を開く. 大きいもの（長い辺 side）は、縮めた後の 2 倍くらいになるように間引いて読む（全部を広げるとメモリを使いすぎる）. */
  private def decode(bs: Array[Byte], side: Int): Option[BufferedImage] = scala.util.Try(reading(bs) { r =>
    val p = r.getDefaultReadParam
    val step = math.max(1, side / (MaxImageSide * 2))
    p.setSourceSubsampling(step, step, 0, 0)
    r.read(0, p)
  }).toOption.flatten

  /**
   * 画像を連携先が受け取れる大きさにする（MaxImageBytes 以下で、長い辺が MaxImageSide 以下なら、そのまま）.
   * 大きければ縮め、PNG・GIF は PNG、ほかは JPEG にする. 縮めても収まらない・読めない（webp など）・画素が多すぎるなら None.
   */
  def fitImage(bs: Array[Byte], ct: String): Option[(Array[Byte], String)] = {
    // 画面の無いサーバーで、描くときに表示の仕組みを探さない
    if System.getProperty("java.awt.headless") == null then System.setProperty("java.awt.headless", "true")
    val dims = scala.util.Try(reading(bs)(r => (r.getWidth(0), r.getHeight(0)))).toOption.flatten
    val small = dims.forall((w, h) => math.max(w, h) <= MaxImageSide)
    if bs.length <= MaxImageBytes && small then Some((bs, ct))
    else
      dims.filter((w, h) => w.toLong * h <= MaxImagePixels).flatMap((w, h) => decode(bs, math.max(w, h))).flatMap { i =>
        val scale = math.min(1.0, MaxImageSide.toDouble / math.max(i.getWidth, i.getHeight))
        val (w, h) = (math.max(1, (i.getWidth * scale).round.toInt), math.max(1, (i.getHeight * scale).round.toInt))
        def encode(format: String, alpha: Boolean): Array[Byte] = {
          val out = new BufferedImage(w, h, if alpha then BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB)
          val g = out.createGraphics()
          g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
          if !alpha then { g.setColor(java.awt.Color.WHITE); g.fillRect(0, 0, w, h) }
          g.drawImage(i, 0, 0, w, h, null)
          g.dispose()
          val o = new ByteArrayOutputStream()
          ImageIO.write(out, format, o)
          o.toByteArray
        }
        val png = ct == "image/png" || ct == "image/gif"
        val first = if png then encode("png", alpha = true) else encode("jpg", alpha = false)
        // PNG で収まらなければ JPEG にする（写真の PNG など）
        val (res, t) =
          if first.length <= MaxImageBytes || !png then (first, if png then "image/png" else "image/jpeg")
          else (encode("jpg", alpha = false), "image/jpeg")
        Option.when(res.length <= MaxImageBytes)((res, t))
      }
  }
}

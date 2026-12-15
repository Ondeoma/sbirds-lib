package sbirds.http

import cats.effect.IO
import org.http4s.*
import org.http4s.headers.{`Content-Length`, `Content-Type`, Authorization, Location}

/** 要求・応答の小さな部品（*Routes の外でも使えるもの）. */
object HttpParts {

  /** クエリのパラメータ（前後の空白を除き、空なら無いものとして扱う）. */
  def param(req: Request[IO], k: String): Option[String] = req.params.get(k).map(_.trim).filter(_.nonEmpty)

  /** `Authorization: Bearer <値>` の値（形の確認〈接頭辞など〉は各サービスで）. */
  def bearer(req: Request[IO]): Option[String] =
    req.headers.get[Authorization].collect { case Authorization(Credentials.Token(AuthScheme.Bearer, t)) => t }

  /**
   * 302 の応答. noStore なら Cache-Control: no-store を付ける.
   * lenient なら、URL として読めない行き先を / にする（SafePath.of を通した % 入りのパスなど）. そうでなければ読めない行き先は例外.
   */
  def redirect(to: String,
               cookie: Option[ResponseCookie] = None,
               noStore: Boolean = false,
               lenient: Boolean = false): Response[IO] = {
    val uri = if lenient then Uri.fromString(to).getOrElse(Uri(path = Uri.Path.Root)) else Uri.unsafeFromString(to)
    val r0 = Response[IO](Status.Found).putHeaders(Location(uri))
    val r = if noStore then r0.putHeaders("Cache-Control" -> "no-store") else r0
    cookie.fold(r)(r.addCookie)
  }

  /**
   * 文字列の応答（JSON 以外. circe の EntityEncoder を import していても JSON の文字列にしないよう、Encoder を明示する）.
   * charset は Content-Type に付ける文字コード（application/json など付けないときは None）.
   */
  def text(status: Status,
           body: String,
           media: MediaType = MediaType.text.plain,
           charset: Option[Charset] = Some(Charset.`UTF-8`)): Response[IO] =
    Response[IO](status).withEntity(body)(using EntityEncoder.stringEncoder)
      .withContentType(charset.fold(`Content-Type`(media))(`Content-Type`(media, _)))

  /** HTML の応答（UTF-8）. csp があれば Content-Security-Policy、noStore なら Cache-Control: no-store を付ける. */
  def html(body: String,
           status: Status = Status.Ok,
           csp: Option[String] = None,
           noStore: Boolean = false): Response[IO] = {
    val r = text(status, body, MediaType.text.html)
    val c = csp.fold(r)(v => r.putHeaders("Content-Security-Policy" -> v))
    if noStore then c.putHeaders("Cache-Control" -> "no-store") else c
  }

  /** 画像の応答（ブラウザに種類を推測させず〈nosniff〉、中のスクリプトなどを動かさない〈CSP〉. JSON の変換に取られないようバイト列のまま返す）. */
  def image(contentType: String,
            data: Array[Byte],
            cache: String = "private, max-age=31536000, immutable"): Response[IO] =
    Response[IO](Status.Ok).withBodyStream(fs2.Stream.emits(data)).putHeaders(
      `Content-Type`(MediaType.unsafeParse(contentType)),
      "Cache-Control" -> cache,
      "X-Content-Type-Options" -> "nosniff",
      "Content-Security-Policy" -> "default-src 'none'"
    )

  /**
   * 保存した画像を Stream のまま返す応答（BlobStore から読んだものなど）. Content-Type は [[imageMediaType]]、
   * Content-Length は size、nosniff を付ける. cache は Cache-Control（既定は 1 日. 共有のキャッシュに置かせるなら
   * "public, max-age=86400"）、csp があれば Content-Security-Policy（"default-src 'none'" など）も付ける.
   */
  def imageStream(contentType: String,
                  body: fs2.Stream[IO, Byte],
                  size: Long,
                  cache: String = "private, max-age=86400",
                  csp: Option[String] = None): Response[IO] = {
    val r = Response[IO](Status.Ok).withEntity(Entity.stream(body, Some(size))).putHeaders(
      `Content-Type`(imageMediaType(contentType)),
      `Content-Length`.unsafeFromLong(size),
      "X-Content-Type-Options" -> "nosniff",
      "Cache-Control" -> cache
    )
    csp.fold(r)(v => r.putHeaders("Content-Security-Policy" -> v))
  }

  /** 保存した画像を返すときの種類（PNG・JPEG・GIF・WebP〈ImageType.Raster〉以外・読めない値は PNG として返す）. */
  def imageMediaType(contentType: String): MediaType =
    MediaType.parse(contentType).toOption.filter(m => sbirds.shared.ImageType.Raster(s"${m.mainType}/${m.subType}"))
      .getOrElse(MediaType.image.png)

  /**
   * Content-Disposition の値（RFC 6266）. 名前は filename* に RFC 5987 の UTF-8 で入れ、filename* を読まない相手向けに
   * ASCII にした filename も併記する（ascii を渡せばそれを、省けば name の ASCII 以外・制御文字・" \\ を _ にしたもの）.
   */
  def contentDisposition(name: String, inline: Boolean = false, ascii: Option[String] = None): String = {
    val plain = ascii.getOrElse(name).map(c => if c < 0x20 || c > 0x7e || c == '"' || c == '\\' then '_' else c)
    s"""${if inline then "inline" else "attachment"}; filename="$plain"; filename*=UTF-8''${rfc5987(name)}"""
  }

  /** RFC 5987 の値（UTF-8 のバイトを、英数字と !#$&+-.^_`|~ 以外は %XX にする）. */
  def rfc5987(s: String): String = {
    val sb = new StringBuilder
    s.getBytes(java.nio.charset.StandardCharsets.UTF_8).foreach { b =>
      val c = (b & 0xff).toChar
      if (c < 0x80 && c.isLetterOrDigit) || "!#$&+-.^_`|~".contains(c) then sb.append(c)
      else sb.append(f"%%${b & 0xff}%02X")
    }
    sb.toString
  }
}

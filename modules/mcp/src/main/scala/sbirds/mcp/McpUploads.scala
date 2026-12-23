package sbirds.mcp

import cats.effect.IO
import io.circe.{ACursor, Decoder, Encoder, Json}
import io.circe.parser.decode
import io.circe.syntax.*
import org.http4s.*
import org.http4s.dsl.Http4sDsl
import org.http4s.headers.Authorization
import org.typelevel.ci.CIString
import sbirds.http.BodyLimit
import sbirds.shared.Bytes

import java.time.Instant
import scala.concurrent.duration.*

/**
 * MCP のツールからファイルを上げる. 渡し方は 2 つで、どちらも REST の添付の受け取りを、呼び出し元の権限で動かす.
 *  - 引数 data に base64 で渡す（小さなファイル. 中身が AI の文脈を通るので、数十 KB まで）.
 *  - data を省くと、期限付きの受け口（PUT /mcp/uploads）に送る curl を返す. AI がコマンドを動かせる環境（Claude Code など）で、
 *    中身を文脈に通さずに大きなファイルを上げられる.
 *
 * 受け口の券（X-Upload-Ticket）は、送り先・ファイル名・期限・呼び出し元の Authorization を暗号化したもの. サーバーに何も持たないので、
 * どのノードでも受けられる. 券でできるのは、決めた送り先に決めた名前で上げることだけで、権限は受けたときにもう一度 REST の側で確かめる
 * （キーを取り消せば使えない）. URL ではなくヘッダーに入れるのは、アクセスログに残さないため.
 *
 * {{{
 * private val uploads = new McpUploads(api, s"$base/mcp/uploads", keys, maxUploadBytes, headers)(describe)
 * lazy val routes = McpServer.routes(host) <+> uploads.routes
 * Tool("add_attachment", "…" + McpUploads.Help, schema(List("key", "name"), ("key" -> …) :: McpUploads.props*), readOnly = false)(
 *   (call, a) => need(a, "key").withArgs(k => uploads.run(call, a, McpUploads.Target(path("api", "tasks", k, "attachments")))))
 * }}}
 *
 * 全体に掛ける本文の上限（BodyLimit）では、/mcp に McpCaller.MaxBodyBytesWithFiles、/mcp/uploads にファイルの上限を許すこと.
 *
 * @param url      外から見た受け口の URL.
 * @param keys     券の暗号化（SecretBox）.
 * @param maxBytes 受け口で受ける大きさの上限.
 * @param headers  内部の呼び出しに足すヘッダー（McpCaller と同じもの）.
 * @param describe 上げた結果（REST の応答）を、利用者（エージェント）に見せる文にする.
 */
final class McpUploads(api: HttpRoutes[IO],
                       url: String,
                       keys: McpUploads.Keys,
                       maxBytes: Long,
                       headers: List[(String, String)] = Nil,
                       ttl: FiniteDuration = McpUploads.DefaultTtl)(describe: (McpUploads.Target, Json) => String) {
  import McpUploads.*

  /** ツールの中身. 引数 name・data・contentType（props）を読む. */
  def run(call: McpCaller, a: ACursor, target: Target): McpTool.Result = {
    val contentType = a.get[String]("contentType").toOption.map(_.trim).filter(_.nonEmpty)
    McpSchema.need(a, "name") match {
      case Left(e) => IO.pure(Left(e))
      case Right(name) =>
        a.get[String]("data").toOption.filter(_.trim.nonEmpty) match {
          case Some(d) =>
            McpCaller.fileData(name, d, contentType) match {
              case Left(e) => IO.pure(Left(e))
              case Right(f) =>
                send(call, target, f.name, f.contentType, Entity.strict(scodec.bits.ByteVector(f.bytes)))
            }
          case None =>
            IO.realTimeInstant.map { now =>
              val file = McpCaller.baseName(name)
              // 種類が無ければ、拡張子から決める
              val ct = McpContent.typeOf(file, contentType.getOrElse(""))
              val auth = Header[Authorization].value(call.auth)
              val ticket = Ticket(auth, target, file, ct, now.plusSeconds(ttl.toSeconds).getEpochSecond)
              Right(command(keys.seal(ticket.asJson.noSpaces), file))
            }
        }
    }
  }

  private def command(ticket: String, name: String): String =
    s"""まだ上げていません。「$name」を上げるには、次のコマンドの <ファイルのパス> を実際のパスに替えて実行してください（${ttl.toMinutes} 分間有効・上限 ${Bytes.format(
        maxBytes
      )}）。
       |curl -sS -X PUT -H 'X-Upload-Ticket: $ticket' -T '<ファイルのパス>' '$url'
       |結果（添付の ID・本文に書く Markdown など）はコマンドの出力に出ます。券はほかの人に見せないでください。
       |コマンドを実行できない・このホストに接続できない環境では、小さなファイル（数十 KB まで）なら data に base64 で渡せます。それより大きいものは、利用者に画面から上げてもらってください。""".stripMargin

  private def send(call: McpCaller, t: Target, name: String, ct: String, body: Entity[IO]): McpTool.Result =
    (if t.raw then call.putStream(t.to, ct, body) else call.uploadStream(t.to, name, ct, body))
      .map(_.map(describe(t, _)))

  private object dsl extends Http4sDsl[IO]
  import dsl.*

  /** 券で受ける口（PUT・POST /mcp/uploads. 本文はファイルの中身そのもの）. 応答は文字. */
  val routes: HttpRoutes[IO] = HttpRoutes.of[IO] {
    case req @ (PUT | POST) -> Root / "mcp" / "uploads" => receive(req)
  }

  private def reply(status: Status, text: String): IO[Response[IO]] =
    IO.pure(Response[IO](status).withEntity(text + "\n")(using EntityEncoder.stringEncoder)
      .putHeaders("Cache-Control" -> "no-store"))

  private def receive(req: Request[IO]): IO[Response[IO]] =
    IO.realTimeInstant.flatMap { now =>
      req.headers.get(TicketHeader).flatMap(h => open(h.head.value, now)) match {
        case None => reply(Status.Forbidden, "アップロードの券が無効か、期限が切れています。ツールをもう一度呼んで、新しい券を受け取ってください")
        case Some(_) if req.contentLength.exists(_ > maxBytes) => tooLarge
        case Some((t, auth)) =>
          val call = new McpCaller(api, auth, headers)
          val body = Entity.stream(BodyLimit.request(req, maxBytes)(TooLarge).body, req.contentLength)
          send(call, t.target, t.name, t.contentType, body).flatMap {
            case Right(text) => reply(Status.Created, text)
            // McpCaller の失敗は「404 見つかりません」の形
            case Left(e) =>
              val code = e.takeWhile(_.isDigit).toIntOption.flatMap(Status.fromInt(_).toOption)
              reply(code.filter(_.code >= 400).getOrElse(Status.BadRequest), e)
          }.handleErrorWith(e => if causes(e).contains(TooLarge) then tooLarge else IO.raiseError(e))
      }
    }

  private def tooLarge = reply(Status.PayloadTooLarge, s"ファイルが大きすぎます（上限 ${Bytes.format(maxBytes)}）")

  private def open(ticket: String, now: Instant): Option[(Ticket, Authorization)] =
    for {
      plain <- keys.open(ticket.trim)
      t <- decode[Ticket](plain).toOption
      if now.getEpochSecond < t.expires
      auth <- Authorization.parse(t.auth).toOption
    } yield (t, auth)
}

object McpUploads {

  /** 券の有効な時間の既定. */
  val DefaultTtl: FiniteDuration = 15.minutes

  val TicketHeader: CIString = CIString("X-Upload-Ticket")

  /** 券の暗号化と復号（開けなければ None）. */
  final case class Keys(seal: String => String, open: String => Option[String])

  object Keys {

    /** サービスの SecretBox から作る: `McpUploads.Keys.of(box.encrypt, box.decrypt)`（文脈を分けるので、DB の秘密の値は券として開けない）. */
    def of(encrypt: (String, String) => String, decrypt: (String, String) => Option[String]): Keys = {
      val context = "mcp.upload:ticket"
      // 前の形式（文脈を確かめない v1 など）は受けない
      Keys(encrypt(_, context), t => Option.when(t.startsWith("v2:"))(t).flatMap(decrypt(_, context)))
    }
  }

  /**
   * 送り先の REST API. raw なら PUT で本文がファイルの中身そのもの、そうでなければ POST の multipart（パート名 file）.
   */
  final case class Target(uri: String, raw: Boolean = false) derives Encoder.AsObject, Decoder {
    def to: Uri = Uri.unsafeFromString(uri)
  }

  object Target {
    def apply(uri: Uri): Target = Target(uri.renderString)
    def raw(uri: Uri): Target = Target(uri.renderString, raw = true)
  }

  private final case class Ticket(auth: String, target: Target, name: String, contentType: String, expires: Long)
    derives Encoder.AsObject, Decoder

  /** ツールの説明に足す、渡し方の文. */
  val Help: String =
    "手元のファイルは data を省いて呼び、返ってくる curl を実行して上げる（大きなファイルはこちら）。" +
      "コマンドを実行できないときは、小さなファイル（数十 KB まで）に限り data に base64 で渡す。"

  /** ツールの引数（name は必須にする）. */
  val props: List[(String, Json)] = List(
    "name" -> McpSchema.str("ファイル名（例: 報告書.pdf）"),
    "data" -> McpSchema.str("ファイルの中身の base64（data:image/png;base64,… の形でもよい）。省くと、上げるためのコマンドを返す"),
    "contentType" -> McpSchema.str("ファイルの種類（例: image/png・application/pdf。省くと data: の種類か拡張子から決める）")
  )

  /** 上げたファイルを本文に書くときの Markdown（画像は ![名前](URL)、ほかは [名前](URL)）. */
  def markdown(name: String, url: String, contentType: String): String = {
    // 角括弧は Markdown の区切りと混ざるので、全角にする（画像の読み取りはエスケープを読まない）
    val label = name.replace('[', '［').replace(']', '］')
    if contentType.startsWith("image/") then s"![$label]($url)" else s"[$label]($url)"
  }

  private case object TooLarge extends RuntimeException("ファイルが大きすぎます")

  private def causes(e: Throwable): List[Throwable] =
    Iterator.iterate(e)(_.getCause).takeWhile(_ != null).take(10).toList
}

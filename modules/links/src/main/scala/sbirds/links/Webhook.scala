package sbirds.links

import cats.effect.*
import org.http4s.*
import org.http4s.client.Client
import org.http4s.headers.`Content-Type`
import sbirds.db.OutboxResult
import sbirds.net.NetGuard

import java.nio.charset.StandardCharsets
import scala.concurrent.duration.*

/**
 * 利用者が決めた URL への Webhook の送信（本文は JSON. HMAC-SHA256 の署名付き）.
 * ヘッダー（service が "Skereru" なら）:
 *  - X-Skereru-Event: イベントの名前
 *  - X-Skereru-Delivery: 送信の ID（送り直しても同じ. 受け手が重複を捨てるのに使う）
 *  - X-Skereru-Signature: "sha256=" + hex(HMAC-SHA256(secret, 本文))
 * 宛先は送るたびに policy で確かめる. http は NetGuard.client（確かめた IP にそのままつなぐ）を渡す.
 */
object Webhook {

  /** 送る中身. body は JSON の文字列（署名はこの文字列そのもので計算する）. */
  final case class Send(url: String, event: String, deliveryId: String, body: String, secret: String)

  def signature(secret: String, body: String): String =
    "sha256=" + sbirds.auth.Crypto.hmacHex(secret, body.getBytes(StandardCharsets.UTF_8))

  /** 送る要求（service は X-{service}-… のヘッダーの名前と User-Agent に使う）. */
  def request(service: String, s: Send): Either[String, Request[IO]] =
    Uri.fromString(s.url.trim).left.map(_ => "URL が正しくありません").map(u =>
      Request[IO](Method.POST, u)
        .withEntity(s.body)(using EntityEncoder.stringEncoder)
        .withContentType(`Content-Type`(MediaType.application.json))
        .putHeaders(
          s"X-$service-Event" -> s.event,
          s"X-$service-Delivery" -> s.deliveryId,
          s"X-$service-Signature" -> signature(s.secret, s.body),
          "User-Agent" -> s"${service.toLowerCase}-webhook"
        )
    )

  /**
   * 結果の文言（サービスごとに今の文言を保つために差し替えられる）.
   * rejected: 宛先を断ったとき、gone: 410 のとき、failed: つながらなかった・時間切れのとき.
   */
  final case class Wording(
    rejected: NetGuard.Rejected => String = _.message,
    gone: String = "HTTP 410（送り先がもう受け付けていません）",
    failed: Throwable => String = e => s"接続できませんでした（${e.getClass.getSimpleName}）")

  /** 送った結果. body は応答の本文の先頭（postReading で読んだときだけ. 読まないときは空）. */
  final case class Delivery(result: OutboxResult, status: Option[Int], body: String = "")

  /**
   * 送る. 2xx は Sent、410（もう要らない）と宛先を断ったときは Skip、そのほかは Retry. 例外の文（内部のホスト名など）は残さない.
   * 応答の状態も返す（記録用）.
   */
  def post(http: Client[IO],
           policy: NetGuard.Policy,
           service: String,
           s: Send,
           timeout: FiniteDuration = 15.seconds,
           wording: Wording = Wording()): IO[(OutboxResult, Option[Int])] =
    deliver(http, policy, service, s, timeout, wording, 0).map(d => (d.result, d.status))

  /** post と同じだが、応答の本文の先頭 maxBody バイトも返す（応答の text を返信に使うときなど）. */
  def postReading(http: Client[IO],
                  policy: NetGuard.Policy,
                  service: String,
                  s: Send,
                  timeout: FiniteDuration = 15.seconds,
                  wording: Wording = Wording(),
                  maxBody: Int = 65536): IO[Delivery] =
    deliver(http, policy, service, s, timeout, wording, maxBody)

  private def deliver(http: Client[IO],
                      policy: NetGuard.Policy,
                      service: String,
                      s: Send,
                      timeout: FiniteDuration,
                      wording: Wording,
                      maxBody: Int): IO[Delivery] =
    request(service, s) match {
      case Left(m) => IO.pure(Delivery(OutboxResult.Skip(m), None))
      case Right(req) =>
        NetGuard.check(req.uri, policy).flatMap {
          case Left(r) => Webhook.logRejected(r).as(Delivery(OutboxResult.Skip(wording.rejected(r)), None))
          case Right(_) =>
            http.run(req).use(r =>
              if (maxBody <= 0) IO.pure(r.status.code -> "")
              else r.body.take(maxBody.toLong).through(fs2.text.utf8.decode).compile.string.map(r.status.code -> _)
            ).timeout(timeout).attempt.flatMap {
              case Right((c, b)) if c >= 200 && c < 300 => IO.pure(Delivery(OutboxResult.Sent, Some(c), b))
              case Right((410, _)) => IO.pure(Delivery(OutboxResult.Skip(wording.gone), Some(410)))
              case Right((c, _)) => IO.pure(Delivery(OutboxResult.Retry(s"HTTP $c"), Some(c)))
              case Left(r: NetGuard.Rejected) =>
                Webhook.logRejected(r).as(Delivery(OutboxResult.Skip(wording.rejected(r)), None))
              case Left(e) => IO.pure(Delivery(OutboxResult.Retry(wording.failed(e)), None))
            }
        }
    }

  /** 送り先を断った理由を、宛先のホストも付けてログに出す（送信の結果に残す文言には入れない）. */
  def logRejected(r: NetGuard.Rejected): IO[Unit] = sbirds.observe.Log.warn(s"送り先を断りました: ${r.detail}")
}

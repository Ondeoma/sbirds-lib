package sbirds.push

import cats.effect.*
import cats.syntax.all.*
import cats.effect.syntax.all.*
import io.circe.Json
import org.http4s.*
import org.http4s.client.Client
import org.typelevel.ci.CIString
import sbirds.observe.{Log, Metrics, Telemetry}
import sbirds.shared.LibErrorCode

import java.util.UUID
import scala.concurrent.duration.*

/**
 * プッシュ通知を送る. VAPID の subject は `VAPID_SUBJECT`（`mailto:` か `https:`. 省略すると公開 URL）.
 * 送れなかった購読（404・410）は消す. 失敗しても呼び出し元の処理は止めない.
 */
final class PushService(store: PushStore, http: Client[IO], keys: VapidKeys, subject: String, service: String) {

  def publicKey: String = keys.publicKey

  def send(userId: UUID, m: PushMessage): IO[Unit] =
    Telemetry.span("push.send")((store.forUser(userId), openMode(userId)).flatMapN((subs, open) =>
      subs.parTraverseN(PushService.Parallel)(s =>
        // 1 台の失敗（壊れた鍵など）で、残りの端末への送信を止めない
        deliver(s, m, open).handleErrorWith(e => Log.report(LibErrorCode.PushFailed, e.getClass.getSimpleName))
      ).void
    )).handleErrorWith(e => Log.report(LibErrorCode.PushFailed, e.getClass.getSimpleName))

  /** 本人の開き方の設定（読めなければ既定）. */
  private def openMode(userId: UUID): IO[String] =
    store.openMode(userId).map(_.filter(PushOpen.all).getOrElse(PushOpen.Default)).handleError(_ => PushOpen.Default)

  /** 本文（JSON）. 暗号化できる大きさ（UTF-8 で 3800 バイト）に収まるまで body を縮める. */
  private def payload(m: PushMessage, open: String): Array[Byte] = {
    def json(body: String) = Json.obj(
      "open" -> Json.fromString(open),
      "title" -> Json.fromString(m.title.take(200)),
      "body" -> Json.fromString(body),
      "url" -> Json.fromString(m.url.take(1000)),
      "tag" -> m.tag.fold(Json.Null)(t => Json.fromString(t.take(200))),
      "badge" -> m.badge.fold(Json.Null)(n => Json.fromInt(math.max(0, n)))
    ).noSpaces.getBytes("UTF-8")
    Iterator.iterate(m.body.take(1000))(b => b.take(b.length / 2)).map(json)
      .find(_.length <= WebPush.MaxPayload).getOrElse(json(""))
  }

  private def deliver(s: Subscription, m: PushMessage, open: String): IO[Unit] =
    if !WebPush.allowedEndpoint(s.endpoint) then store.remove(s.endpoint)
    else {
      for {
        now <- IO.realTime.map(_.toSeconds)
        body <- IO(WebPush.encrypt(s, payload(m, open)))
        req = Request[IO](Method.POST, Uri.unsafeFromString(s.endpoint))
          .withEntity(body)
          .putHeaders(
            Header.Raw(CIString("Authorization"), WebPush.vapidAuthorization(keys, s.endpoint, subject, now)),
            Header.Raw(CIString("Content-Encoding"), "aes128gcm"),
            Header.Raw(CIString("Content-Type"), "application/octet-stream"),
            Header.Raw(CIString("TTL"), "86400"),
            Header.Raw(CIString("Urgency"), "normal")
          )
        code <- http.run(req).use(r => IO.pure(r.status.code)).timeout(15.seconds).attempt
        _ <- code match {
          case Right(c) if c >= 200 && c < 300 =>
            store.touch(s.endpoint) *> Metrics.count(s"$service.push.sent", "result" -> "ok")
          case Right(c) if c == 404 || c == 410 =>
            store.remove(s.endpoint) *> Metrics.count(s"$service.push.sent", "result" -> "gone")
          case Right(c) => Log.report(LibErrorCode.PushRejected, s"HTTP $c") *>
              Metrics.count(s"$service.push.sent", "result" -> "error")
          case Left(e) => Log.report(LibErrorCode.PushFailed, e.getClass.getSimpleName) *>
              Metrics.count(s"$service.push.sent", "result" -> "error")
        }
      } yield ()
    }
}

object PushService {

  /** 1 人の端末へ同時に送る数. */
  val Parallel: Int = 4

  def create(store: PushStore, http: Client[IO], publicUrl: String, service: String): IO[PushService] =
    (store.ensurePrefs *> store.vapidKeys).map { k =>
      val subject = sys.env.get("VAPID_SUBJECT").map(_.trim).filter(s =>
        s.startsWith("mailto:") || s.startsWith("https://")
      ).getOrElse(publicUrl)
      new PushService(store, http, k, subject, service)
    }
}

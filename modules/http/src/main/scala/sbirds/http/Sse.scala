package sbirds.http

import cats.effect.IO
import fs2.Stream
import io.circe.Json
import org.http4s.*
import sbirds.observe.Metrics

import scala.concurrent.duration.*

/** 画面への知らせ（Server-Sent Events）の応答. */
object Sse {

  /** 切れたときに、ブラウザがつなぎ直すまでの間. */
  val Retry: FiniteDuration = 5.seconds

  /** 接続が切られないよう、空の行を送る間隔. */
  val Ping: FiniteDuration = 20.seconds

  /** つながっている間に、まだ使える人かを確かめ直す間隔. */
  val Recheck: FiniteDuration = 1.minute

  def event(kind: String, data: Json = Json.obj()): ServerSentEvent = raw(kind, data.noSpaces)

  /** 中身がもう文字列になっているもの. */
  def raw(kind: String, data: String): ServerSentEvent = ServerSentEvent(data = Some(data), eventType = Some(kind))

  /**
   * events を流す応答.
   *  - 接続の数を metric（UpDownCounter）に数える
   *  - recheck ごとに alive を確かめ、無効にされた・IdP で止められた・ログアウトした人の接続は切る
   *    （確かめるのに失敗したときは切らない. DB の一時的な不調で、全員が一度につなぎ直すのを避ける）
   */
  def response(metric: String,
               alive: IO[Boolean],
               recheck: FiniteDuration = Recheck)(events: Stream[IO, ServerSentEvent]): Response[IO] = {
    val ping = Stream.awakeEvery[IO](Ping).as(ServerSentEvent(comment = Some("ping")))
    val gone = Stream.awakeEvery[IO](recheck).evalMap(_ => alive.handleError(_ => true)).map(!_)
    val hello = Stream.emit(ServerSentEvent(retry = Some(Retry), comment = Some("hello")))
    val body = (hello ++ events.mergeHaltL(ping)).interruptWhen(gone)
    val counted = Stream.bracket(Metrics.upDown(metric, 1))(_ => Metrics.upDown(metric, -1)) >> body
    Response[IO](Status.Ok)
      .withEntity(counted)
      .putHeaders("Cache-Control" -> "no-cache", "X-Accel-Buffering" -> "no")
  }
}

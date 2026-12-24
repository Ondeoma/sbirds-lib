package sbirds.web

import io.github.ondeoma.scalactive.components.ComponentManager.*
import org.scalajs.dom

import scala.scalajs.js

/**
 * サーバーからの知らせ（SSE）を受けて、表示中のものを取り直す仕組み.
 *  - 知らせが続けて届いても、delay の間にまとめて 1 回だけ sync を呼ぶ
 *  - つながっている間は、念のため idle ごとに 1 回だけ取り直す. つながらない間は offline ごとに取り直す
 *  - つなぎ直したときは、切れていた間の分を取り直す
 *  - サーバーに断られて（503・429 など）ブラウザがつなぎ直すのをやめたものは、作り直す
 *
 * {{{
 * private val live = new LiveStream(() => Option.when(me.v.isDefined)("/api/stream"), () => refresh())
 * live.start()    // 画面を開いたとき 1 回
 * live.connect()  // ログインが分かったとき・見ている対象（URL）が変わったとき
 * live.soon()     // 自分の操作の直後
 * }}}
 *
 * @param url       つなぐ先（まだつながないときは None. 前と変わっていれば、つなぎ直す）
 * @param sync      取り直す処理
 * @param on        change・notify（どちらも soon を呼ぶ）のほかに受ける知らせ、または change・notify の扱いの差し替え（中身を渡す）
 * @param onOpen    つながったときに、取り直しのほかにすること
 * @param stale     時間を待たずに取り直すべきか（取りこぼしがあると分かっているとき）
 * @param onVisible 画面が見えるようになったとき、いつも取り直すか（偽なら、必要なときだけ）
 */
final class LiveStream(url: () => Option[String],
                       sync: () => Unit,
                       on: Map[String, String => Unit] = Map.empty,
                       onOpen: () => Unit = () => (),
                       stale: () => Boolean = () => false,
                       onVisible: Boolean = true,
                       delay: Double = 300,
                       tick: Double = 15000,
                       offline: Double = 0,
                       idle: Double = 60000) {

  private var pending: Option[Int] = None
  private var last = 0.0
  private var started = false

  /** 接続（Scalactive の useEventSource. 断られてブラウザがやめたものは、tick ごとに作り直す）. 最初の connect で作る. */
  private lazy val stream: EventStream = useEventSource(
    url(),
    Map[String, String => Unit]("change" -> (_ => soon()), "notify" -> (_ => soon())) ++ on,
    onOpen = { soon(); onOpen() },
    retry = tick
  )
  private var used = false

  /** つながっているか. */
  def live: Boolean = used && stream.open.v

  /** すぐに取り直す. */
  def now(): Unit = { last = js.Date.now(); sync() }

  /** 少し待ってから、まとめて 1 回だけ取り直す. */
  def soon(): Unit =
    if (pending.isEmpty) pending = Some(dom.window.setTimeout(() => { pending = None; now() }, delay))

  /** つなぐ（つないであれば何もしない. つなぐ先が変わっていれば、つなぎ直す）. */
  def connect(): Unit = { used = true; stream.connect() }

  private def visible: Boolean = dom.document.visibilityState.toString == "visible"

  private def check(): Unit = {
    val waited = js.Date.now() - last
    if (visible && (stale() || waited > (if (live) idle else offline))) now()
  }

  /** 定期的な確かめを始める（2 回目からは何もしない）. */
  def start(): Unit = if (!started) {
    started = true
    dom.window.setInterval(() => check(), tick)
    dom.document.addEventListener(
      "visibilitychange",
      (_: dom.Event) => if (visible) { if (onVisible) now() else check() }
    )
  }
}

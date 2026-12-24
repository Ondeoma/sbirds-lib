package sbirds.web

import org.scalajs.dom

import scala.concurrent.Future
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js

/**
 * 共有する画面を選ぶ（getDisplayMedia）. Mac ではウィンドウ・画面全体・その音を取り込むのに OS の許可が要り、
 * ページからは許可の有無を調べることも、先に許可だけを求めることもできない. そのため、この端末で初めて共有する前に説明を出し、
 * 許可が無くて始められない（または映像が届かない・真っ暗な）ときは、直し方とやり直すボタンを出す.
 * prefs は、説明を出したことを覚えておく先. video は映像の条件（フレームレート・大きさ）.
 */
object ScreenCapture {

  private val GuidedKey = "share.guided"

  /** 映像が届くのを待つ時間（ミリ秒）. */
  private val FirstFrameMs = 5000

  private def mediaDevices: js.Dynamic = dom.window.navigator.asInstanceOf[js.Dynamic].mediaDevices

  def available: Boolean = !js.isUndefined(mediaDevices) && !js.isUndefined(mediaDevices.getDisplayMedia)

  /** 選ぶ画面を開いている間（二重に開かない）. */
  private var picking = false

  /** 選んでもらい、取り込めたら f. */
  def pick(prefs: LocalPrefs, video: => js.Dynamic)(f: js.Dynamic => Unit): Unit =
    if (!available) Toasts.show("このブラウザでは画面共有を使えません", error = true)
    else if (Platform.mac && prefs.get(GuidedKey, "0") != "1")
      Dialog.confirm(
        """画面を共有する前に
          |
          |ウィンドウや画面全体を初めて共有するとき、Mac から「画面とシステムオーディオの録音」の許可を求められることがあります。「許可」を選んでください。
          |音も共有するときは、続けてもう一度求められることがあります。
          |
          |ブラウザのタブだけを共有するなら、この許可は要りません。""".stripMargin,
        "共有する画面を選ぶ",
        danger = false
      ) {
        prefs.set(GuidedKey, "1")
        open(audio = true, video, f)
      }
    else open(audio = true, video, f)

  private def open(audio: Boolean, video: => js.Dynamic, f: js.Dynamic => Unit): Unit = if (!picking) {
    picking = true
    // 同期の例外（引数を受け付けない古いブラウザなど）も失敗として扱う
    val p =
      try
        mediaDevices.getDisplayMedia(js.Dynamic.literal(
          video = video,
          audio = audio
        )).asInstanceOf[js.Promise[js.Dynamic]].toFuture
      catch { case e: Throwable => Future.failed(e) }
    p.onComplete { r =>
      picking = false
      r.fold(e => failed(e, audio, video, f), f)
    }
  }

  /** 始められなかったとき. 選ぶのをやめただけなら何も出さない. */
  private def failed(e: Throwable, audio: Boolean, video: => js.Dynamic, f: js.Dynamic => Unit): Unit = {
    val (name, message) = e match {
      case js.JavaScriptException(x) if x != null =>
        val d = x.asInstanceOf[js.Dynamic]
        (s"${d.name}", s"${d.message}")
      case _ => ("", Option(e.getMessage).getOrElse(e.toString))
    }
    dom.console.warn(s"getDisplayMedia failed: $name: $message")
    val m = message.toLowerCase
    if (name == "NotAllowedError" && !m.contains("system")) ()
    else if (name == "NotAllowedError") retry("画面を共有できませんでした。画面の取り込みが許可されていません。", video, f)
    else if (audio && m.contains("audio"))
      Dialog.confirm(s"音を取り込めなかったため、画面を共有できませんでした。$howTo\n\n音なしなら、このまま共有できることがあります。", "音なしで選び直す", danger = false)(
        open(audio = false, video, f)
      )
    else retry(s"画面を共有できませんでした（$message）。", video, f)
  }

  private def retry(lead: String, video: => js.Dynamic, f: js.Dynamic => Unit): Unit =
    Dialog.confirm(lead + howTo, "もう一度選ぶ", danger = false)(open(audio = true, video, f))

  /** 許可の直し方（Mac だけ）. */
  private def howTo: String =
    if (!Platform.mac) ""
    else
      """
        |
        |Mac の「システム設定」→「プライバシーとセキュリティ」→「画面とシステムオーディオの録音」で、お使いのブラウザをオンにしてください。オンにした後、ブラウザの再起動が要ることがあります。""".stripMargin

  /** 始まったのに映像が1枚も届かない・真っ暗なら、共有している本人に知らせる（stillOn は、まだ同じ共有を続けているか）. */
  def watchFrames(s: js.Dynamic, stillOn: () => Boolean): Unit = {
    val v = dom.document.createElement("video").asInstanceOf[dom.HTMLVideoElement]
    val d = v.asInstanceOf[js.Dynamic]
    v.muted = true
    d.srcObject = s
    d.play().asInstanceOf[js.Promise[Unit]].`catch`((_: Any) => ())
    def check(): Unit = {
      dom.window.setTimeout(
        () =>
          if (!stillOn()) d.srcObject = null
          // 隠れているページでは映像が進まないことがあるので、見えるようになるまで決めない
          else if (dom.document.asInstanceOf[js.Dynamic].visibilityState.toString != "visible") check()
          else {
            val problem =
              if (v.videoWidth == 0) Some("映像が届いていません") else Option.when(black(v))("映像が真っ暗です")
            d.srcObject = null
            problem.foreach(p =>
              Dialog.alert(
                s"共有を始めましたが、${p}（ほかの人にも見えていません）。\n\nウィンドウを最小化しているときは、元に戻してください。動画の配信など、取り込みを禁じているアプリは映りません。$howTo"
              )
            )
          },
        FirstFrameMs
      )
      ()
    }
    check()
  }

  /** いまの映像が真っ黒か（小さく描いて、どの点もほぼ黒なら. 暗い色の画面は、文字や枠の分だけ明るい点が残る）. */
  private def black(v: dom.HTMLVideoElement): Boolean = scala.util.Try {
    val c = dom.document.createElement("canvas").asInstanceOf[dom.HTMLCanvasElement]
    c.width = 64
    c.height = 36
    val g = c.getContext("2d").asInstanceOf[dom.CanvasRenderingContext2D]
    g.drawImage(v.asInstanceOf[dom.HTMLElement], 0, 0, c.width.toDouble, c.height.toDouble)
    val px = g.getImageData(0, 0, c.width, c.height).data
    (0 until px.length).forall(i => i % 4 == 3 || px(i) < 4)
  }.getOrElse(false)
}

package sbirds.web

import io.github.ondeoma.scalactive.reactive.*
import org.scalajs.dom
import sbirds.shared.{TimeFormat, TimeParts, Timestamp}

import scala.scalajs.js

/**
 * 投稿などの日時の表示と、その個人設定（「3分前」のように書くか・日時の形式）.
 * 設定はこの端末に記憶する（設定の部品は parts/TimeSettings.st）. サーバーに保存するサービスは、読んだ値を setRelative・setFormat で入れる.
 *
 * ago・at・posted は、設定と時計（now）を `.v` で読むので、`.st` の {{ }} の中で呼べば、時間がたったとき・設定を変えたときに書き直される.
 */
object Times {

  private object Prefs extends LocalPrefs("sbirds")

  /** 「たった今」「3分前」のように書くか（既定はオン）. */
  val relative: RV[Boolean] = RV(Prefs.get("timeRelative", "1") == "1")

  /** 日時の形式（TimeFormat）. */
  val format: RV[String] = RV(Prefs.get("timeFormat", TimeFormat.Default))

  def setRelative(on: Boolean): Unit = { relative := on; Prefs.set("timeRelative", if (on) "1" else "0") }

  def setFormat(f: String): Unit = { format := f; Prefs.set("timeFormat", f) }

  /** 書き直すきっかけの時計. 画面が隠れている間は、ブラウザがタイマーを遅らせるので、戻ったときにも進める. */
  private val now: RV[Double] = RV(js.Date.now())
  dom.window.setInterval(() => now := js.Date.now(), 20000)
  dom.document.addEventListener("visibilitychange", (_: dom.Event) => if (!dom.document.hidden) now := js.Date.now())

  /** 今までの秒数. */
  private def seconds(t: Timestamp): Double = { now.v; (js.Date.now() - t.toEpochMilli) / 1000 }

  def parts(d: js.Date): TimeParts = TimeParts(
    d.getFullYear().toInt,
    d.getMonth().toInt + 1,
    d.getDate().toInt,
    "日月火水木金土".charAt(d.getDay().toInt),
    d.getHours().toInt,
    d.getMinutes().toInt,
    d.getSeconds().toInt
  )

  private def write(t: Timestamp)(f: (TimeParts, TimeParts, TimeParts) => String): String = {
    val d = t.toDate
    if (d.getTime().isNaN) t.iso
    else {
      val y = new js.Date()
      y.setDate(y.getDate() - 1)
      f(parts(d), parts(new js.Date()), parts(y))
    }
  }

  /** 1 時間以内なら「たった今」「3分前」（設定がオフなら None）. */
  def recent(t: Timestamp): Option[String] = if (relative.v) TimeFormat.recent(seconds(t)) else None

  /** 形式 f で（日付の区切りのある一覧用. 時刻だけの形式では日付を書かない）. */
  def render(t: Timestamp, f: String): String = write(t)(TimeFormat.render(f, _, _, _))

  /** 形式 f で（日付の区切りの無い所用）. */
  def renderFull(t: Timestamp, f: String): String = write(t)(TimeFormat.renderFull(f, _, _, _))

  /** 日付の区切りのある一覧での日時: 1 時間以内は「3分前」、それより前は選んだ形式（既定は時刻だけ）. */
  def posted(t: Timestamp): String = recent(t).getOrElse(render(t, format.v))

  /** 日時: 1 時間以内は「3分前」、それより前は選んだ形式（既定は 2026/11/15 09:30）. */
  def at(t: Timestamp): String = recent(t).getOrElse(renderFull(t, format.v))

  /** 「3分前」「2時間前」「5日前」. 7 日を超えたら日付（2026/11/15）. 設定がオフなら、選んだ形式の日時. */
  def ago(t: Timestamp): String =
    if (relative.v) TimeFormat.ago(seconds(t)).getOrElse(Dates.dateTime(t).take(10)) else renderFull(t, format.v)

}

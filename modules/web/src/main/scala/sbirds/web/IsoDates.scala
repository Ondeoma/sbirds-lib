package sbirds.web

import sbirds.shared.Timestamp

import scala.scalajs.js

/**
 * ISO 8601 の文字列の日時を、この端末の時刻で表示する（API が日時を文字列で返すサービス用. Timestamp なら Dates）.
 * 各サービスの Fmt から `export sbirds.web.IsoDates.{ago, at, dateTime, posted, span, time}` で使う.
 */
object IsoDates {
  private def pad(n: Double, w: Int = 2): String = { val s = n.toInt.toString; "0" * math.max(0, w - s.length) + s }

  /** 2026/11/17 09:08（読めなければそのまま）. */
  def dateTime(iso: String): String = Dates.dateTime(Timestamp(iso))

  /** 09:08:30. */
  def time(iso: String): String = {
    val d = new js.Date(iso); s"${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}"
  }

  /** 「3分前」（Times.ago）. */
  def ago(iso: String): String = Times.ago(Timestamp(iso))

  /** 1 時間以内は「3分前」、それより前は日時（Times.at）. */
  def at(iso: String): String = Times.at(Timestamp(iso))

  /** 日付の区切りのある一覧・その日のうちのやり取りの日時（Times.posted）. */
  def posted(iso: String): String = Times.posted(Timestamp(iso))

  /** 期間（3時間12分）. to が None なら今まで. */
  def span(from: String, to: Option[String]): String = {
    val sec = ((to.map(js.Date.parse).getOrElse(js.Date.now()) - js.Date.parse(from)) / 1000).toLong.max(0)
    if (sec < 60) s"${sec}秒"
    else if (sec < 3600) s"${sec / 60}分"
    else if (sec < 86400) s"${sec / 3600}時間${(sec % 3600) / 60}分"
    else s"${sec / 86400}日${(sec % 86400) / 3600}時間"
  }
}

package sbirds.web

import scala.scalajs.js

/**
 * ISO 8601 の文字列の日時を、この端末の時刻で表示する（API が日時を文字列で返すサービス用. Timestamp なら Dates）.
 * 各サービスの Fmt から `export sbirds.web.IsoDates.{ago, dateTime, span, time}` で使う.
 */
object IsoDates {
  private def pad(n: Double, w: Int = 2): String = { val s = n.toInt.toString; "0" * math.max(0, w - s.length) + s }

  /** 2026-11-17 09:08（読めなければそのまま）. */
  def dateTime(iso: String): String = {
    val d = new js.Date(iso)
    if (d.getTime().isNaN) iso
    else
      s"${d.getFullYear().toInt}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}"
  }

  /** 09:08:30. */
  def time(iso: String): String = {
    val d = new js.Date(iso); s"${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}"
  }

  /** 「たった今」「3分前」「2時間前」「5日前」. 30 日を超えたら日付（2026-11-17）. */
  def ago(iso: String): String = {
    val diff = (js.Date.now() - js.Date.parse(iso)) / 1000
    if (diff < 60) "たった今"
    else if (diff < 3600) s"${(diff / 60).toInt}分前"
    else if (diff < 86400) s"${(diff / 3600).toInt}時間前"
    else if (diff < 86400 * 30) s"${(diff / 86400).toInt}日前"
    else dateTime(iso).take(10)
  }

  /** 期間（3時間12分）. to が None なら今まで. */
  def span(from: String, to: Option[String]): String = {
    val sec = ((to.map(js.Date.parse).getOrElse(js.Date.now()) - js.Date.parse(from)) / 1000).toLong.max(0)
    if (sec < 60) s"${sec}秒"
    else if (sec < 3600) s"${sec / 60}分"
    else if (sec < 86400) s"${sec / 3600}時間${(sec % 3600) / 60}分"
    else s"${sec / 86400}日${(sec % 86400) / 3600}時間"
  }
}

package sbirds.shared

/** 日時の部品（画面のタイムゾーンでの値. month は 1〜12）. */
final case class TimeParts(year: Int, month: Int, day: Int, weekday: Char, hour: Int, minute: Int, second: Int)

/** 投稿などの日時の形式（個人設定）と、「3分前」のような書き方. 画面では sbirds.web.Times で使う. */
object TimeFormat {
  val Time = "time"
  val TimeSec = "time_sec"
  val Time12 = "time_12"
  val Day = "day"
  val DaySec = "day_sec"
  val Full = "full"
  val FullSec = "full_sec"
  val Default: String = Time
  val all: List[String] = List(Time, TimeSec, Time12, Day, DaySec, Full, FullSec)

  /** 日付の区切りの無い一覧で選べる形式（renderFull で書くと同じになる Full・FullSec を除く）. */
  val forLists: List[String] = List(Time, TimeSec, Time12, Day, DaySec)

  /** 「たった今」「3分前」. 1 時間以上前と、1 分より先の日時は None. */
  def recent(seconds: Double): Option[String] =
    if (seconds < -60 || seconds >= 3600) None
    else if (seconds < 60) Some("たった今")
    else Some(s"${(seconds / 60).toInt}分前")

  /** 「たった今」「3分前」「2時間前」「5日前」. 7 日以上前は None. */
  def ago(seconds: Double): Option[String] =
    if (seconds < 60) Some("たった今")
    else if (seconds < 86400 && seconds >= 3600) Some(s"${(seconds / 3600).toInt}時間前")
    else if (seconds < 86400 * 7 && seconds >= 86400) Some(s"${(seconds / 86400).toInt}日前")
    else recent(seconds)

  /** 時刻だけの形式か（日付は一覧の日付の区切りで分かる）. */
  def timeOnly(f: String): Boolean = f == Time || f == TimeSec || f == Time12

  /** 形式に合わせて書く. today は今日の日時（今日・昨日を言葉で書き、今年の年を省くため）、yesterday は昨日. */
  def render(f: String, t: TimeParts, today: TimeParts, yesterday: TimeParts): String = {
    val hm = f"${t.hour}%02d:${t.minute}%02d"
    val hms = f"$hm:${t.second}%02d"
    def same(a: TimeParts) = a.year == t.year && a.month == t.month && a.day == t.day
    def day =
      if (same(today)) "今日"
      else if (same(yesterday)) "昨日"
      else (if (t.year == today.year) "" else s"${t.year}/") + s"${t.month}/${t.day}(${t.weekday})"
    def date = f"${t.year}%04d/${t.month}%02d/${t.day}%02d"
    f match {
      case TimeSec => hms
      case Time12 => (if (t.hour < 12) "午前" else "午後") + f"${t.hour % 12}:${t.minute}%02d"
      case Day => s"$day $hm"
      case DaySec => s"$day $hms"
      case Full => s"$date $hm"
      case FullSec => s"$date $hms"
      case _ => hm
    }
  }

  /** 日付の区切りの無い一覧での書き方（時刻だけの形式なら日付を足す）. */
  def renderFull(f: String, t: TimeParts, today: TimeParts, yesterday: TimeParts): String =
    if (timeOnly(f) || !all.contains(f)) f"${t.year}%04d/${t.month}%02d/${t.day}%02d ${render(f, t, today, yesterday)}"
    else render(f, t, today, yesterday)
}

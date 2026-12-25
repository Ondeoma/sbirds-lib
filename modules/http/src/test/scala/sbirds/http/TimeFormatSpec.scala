package sbirds.http

import munit.FunSuite
import sbirds.shared.{TimeFormat, TimeParts}

/** 日時の形式（TimeFormat）と「3分前」. */
class TimeFormatSpec extends FunSuite {

  private val today = TimeParts(2026, 1, 1, '木', 9, 0, 0)
  private val yesterday = TimeParts(2025, 12, 31, '水', 9, 0, 0)
  private val a = TimeParts(2026, 1, 1, '木', 15, 5, 7)

  private def r(f: String, t: TimeParts): String = TimeFormat.render(f, t, today, yesterday)

  test("今日・昨日は言葉で、今年の日付は年を省く. 知らない形式は既定（時刻だけ）") {
    assertEquals(
      TimeFormat.all.map(r(_, a)),
      List("15:05", "15:05:07", "午後3:05", "今日 15:05", "今日 15:05:07", "2026/01/01 15:05", "2026/01/01 15:05:07")
    )
    assertEquals(r(TimeFormat.Time12, a.copy(hour = 0)), "午前0:05")
    assertEquals(r(TimeFormat.Day, yesterday), "昨日 09:00")
    assertEquals(r(TimeFormat.Day, TimeParts(2025, 12, 30, '火', 9, 0, 0)), "2025/12/30(火) 09:00")
    assertEquals(r(TimeFormat.Day, TimeParts(2026, 3, 2, '月', 9, 0, 0)), "3/2(月) 09:00")
    assertEquals(r("x", a), "15:05")
  }

  test("日付の区切りの無い所では、時刻だけの形式に日付を足す") {
    assertEquals(
      (TimeFormat.forLists :+ "x").map(TimeFormat.renderFull(_, a, today, yesterday)),
      List(
        "2026/01/01 15:05",
        "2026/01/01 15:05:07",
        "2026/01/01 午後3:05",
        "今日 15:05",
        "今日 15:05:07",
        "2026/01/01 15:05"
      )
    )
  }

  test("1 時間以内だけ「3分前」（時計のずれで少し先の日時は「たった今」、先の予定は書かない）") {
    assertEquals(
      List(-3000.0, -5.0, 59.9, 60.0, 3599.0, 3600.0).map(TimeFormat.recent),
      List(None, Some("たった今"), Some("たった今"), Some("1分前"), Some("59分前"), None)
    )
    assertEquals(
      List(0.0, 3599.0, 3600.0, 86399.0, 86400.0, 86400.0 * 7).map(TimeFormat.ago),
      List(Some("たった今"), Some("59分前"), Some("1時間前"), Some("23時間前"), Some("1日前"), None)
    )
  }
}

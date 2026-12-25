package sbirds.web

import sbirds.shared.{TimeFormat, Timestamp}

/** 日時の表示（日本語）. 各サービスの Fmt から `export sbirds.web.Dates.{ago, at, dateTime}` で使う. */
object Dates {

  /** 2026/11/15 09:30（期限・予定・監査ログなど、いつも正確な日時を出す所と、title 用）. */
  def dateTime(t: Timestamp): String = Times.render(t, TimeFormat.Full)

  // 投稿・更新など「いつ書かれたか」の表示. 個人設定（Times）に合わせて書く
  export Times.{ago, at}

}

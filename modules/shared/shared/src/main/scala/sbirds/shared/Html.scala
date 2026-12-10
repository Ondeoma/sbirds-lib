package sbirds.shared

/** HTML に埋め込む文字の扱い（サーバーの画面・メール・開発用の IdP で同じものを使う）. */
object Html {

  /** 本文・属性の値に入れる文字のエスケープ（& < > " '）. */
  def escape(s: String): String =
    s.flatMap {
      case '&' => "&amp;"
      case '<' => "&lt;"
      case '>' => "&gt;"
      case '"' => "&quot;"
      case '\'' => "&#39;"
      case c => c.toString
    }
}

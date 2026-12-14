package sbirds.shared

/** HTML に埋め込む文字の扱い（サーバーの画面・メール・開発用の IdP・各サービスの画面で同じものを使う）. */
object Html {

  /** 本文・属性の値に入れる文字のエスケープ（& < > " '）. XML の本文・属性の値にもそのまま使える. */
  def escape(s: String): String = {
    val b = new java.lang.StringBuilder(s.length + 16)
    s.foreach {
      case '&' => b.append("&amp;")
      case '<' => b.append("&lt;")
      case '>' => b.append("&gt;")
      case '"' => b.append("&quot;")
      case '\'' => b.append("&#39;")
      case c => b.append(c)
    }
    b.toString
  }

  /** よく使う文字参照を元の文字に戻す（escape の逆と &nbsp;・&#x27;. &amp; は最後に戻す. "&amp;lt;" を "<" にしないため）. */
  def unescape(s: String): String =
    s.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
      .replace("&#39;", "'").replace("&#x27;", "'").replace("&amp;", "&")

  /** HTML のタグを除いた文字（一覧の短い表示用. 空白は 1 つにまとめる）. */
  def text(html: String): String = unescape(html.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim)
}

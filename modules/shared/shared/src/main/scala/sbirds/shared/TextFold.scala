package sbirds.shared

/**
 * 表記ブレを吸収した比べ方（候補の絞り込み・検索）. 全角・半角（NFKC）、英字の大小、カタカナ・ひらがなをそろえる.
 * 例: 「ｶﾀｶﾅ」「カタカナ」「かたかな」は同じ、「ＡＢＣ」「abc」も同じ.
 * DB の側でそろえるときは sbirds.db.Sql.folded（同じ規則を SQL の normalize・lower・translate で行う）.
 */
object TextFold {

  /** カタカナ（ァ〜ヶ）と、それに当たるひらがな（ぁ〜ゖ）. 同じ位置の文字が対になる. */
  val Katakana: String = ('ァ' to 'ヶ').mkString
  val Hiragana: String = Katakana.map(c => (c - 0x60).toChar)

  /** 比べる形にする. */
  def apply(s: String): String =
    Nfkc(s).toLowerCase.map(c => if (c >= 'ァ' && c <= 'ヶ') (c - 0x60).toChar else c)

  /** text が q を含むか（q が空白だけなら含む）. */
  def contains(text: String, q: String): Boolean = {
    val f = apply(q.trim)
    f.isEmpty || apply(text).contains(f)
  }
}

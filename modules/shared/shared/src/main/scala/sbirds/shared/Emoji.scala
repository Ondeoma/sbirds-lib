package sbirds.shared

/** 絵文字の判定（リアクション・アイコンなどに使える 1 つの絵文字か）. */
object Emoji {

  /**
   * 絵文字 1 つか（肌の色・ZWJ でつないだもの・旗・キーキャップを含む）. 文字・記号を混ぜたものや、2 つ並べたものは断る.
   * 絵文字を選ぶ欄の検索は、各サービスの分類にない絵文字（🙇 など）も出すので、リアクションの受け付けはこれで確かめる.
   */
  def isOne(e: String): Boolean = {
    val ZWJ = 0x200d
    def ri(c: Int) = c >= 0x1f1e6 && c <= 0x1f1ff
    def base(c: Int) =
      (c >= 0x1f000 && c <= 0x1faff) ||
        (c >= 0x2600 && c <= 0x27bf) ||
        (c >= 0x2300 && c <= 0x23ff) ||
        (c >= 0x2190 && c <= 0x21ff) ||
        (c >= 0x2b00 && c <= 0x2bff) ||
        (c >= 0x2900 && c <= 0x297f) ||
        (c >= 0x25a0 && c <= 0x25ff) ||
        Set(0xa9, 0xae, 0x203c, 0x2049, 0x2122, 0x2139, 0x24c2, 0x3030, 0x303d, 0x3297, 0x3299)(c)
    def mod(c: Int) =
      c == ZWJ || c == 0xfe0f || c == 0xfe0e || c == 0x20e3 ||
        (c >= 0x1f3fb && c <= 0x1f3ff) ||
        (c >= 0xe0020 && c <= 0xe007f)
    val cps = {
      val b = List.newBuilder[Int]
      var i = 0
      while (i < e.length) { val c = e.codePointAt(i); b += c; i += Character.charCount(c) }
      b.result()
    }
    // キーキャップ（1️⃣ #️⃣ など）は、英数字の後に FE0F と 20E3
    val keycap = cps match {
      case k :: rest => "0123456789#*".contains(k.toChar) && k < 128 &&
        (rest == List(0x20e3) || rest == List(0xfe0f, 0x20e3))
      case _ => false
    }
    keycap ||
    (e.length <= 32 && cps.headOption.exists(base) && cps.zip(cps.drop(1)).forall { (prev, c) =>
      mod(c) ||
      (base(c) && (prev == ZWJ || (ri(c) && ri(prev) && cps.count(ri) == 2)))
    })
  }
}

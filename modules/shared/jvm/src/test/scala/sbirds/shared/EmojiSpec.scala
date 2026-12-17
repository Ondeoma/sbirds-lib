package sbirds.shared

import munit.FunSuite

class EmojiSpec extends FunSuite {

  test("絵文字 1 つなら true（肌の色・ZWJ・旗・キーキャップを含む）. 文字を混ぜたもの・2 つ並べたものは false") {
    val ok = List("🙇", "🙇‍♂️", "👍🏽", "🇯🇵", "1️⃣", "#️⃣", "❤️", "👨‍👩‍👧", "🏳️‍🌈", "🏴󠁧󠁢󠁳󠁣󠁴󠁿", "😄", "👀")
    ok.foreach(e => assert(Emoji.isOne(e), e))
    val ng = List("", "a", "1", "🙇a", "👍👍", "🇯🇵🇺🇸", "<b>", "🙇 ", "‍🙇", ":a:", "ok", ":custom_1:")
    ng.foreach(e => assert(!Emoji.isOne(e), e))
  }
}

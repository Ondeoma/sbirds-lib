package sbirds.shared

/** 表記ブレの吸収（全角・半角、英字の大小、カタカナ・ひらがな）. */
class TextFoldSpec extends munit.FunSuite {

  test("カタカナ・ひらがな・半角カナ・全角英数・大文字をそろえる") {
    assertEquals(TextFold("ｶﾀｶﾅ"), "かたかな")
    assertEquals(TextFold("カタカナ"), "かたかな")
    assertEquals(TextFold("ＡＢＣ１２３"), "abc123")
    assertEquals(TextFold("ﾊﾟｿｺﾝ"), "ぱそこん")
    assertEquals(TextFold("ヴァイオリン"), "ゔぁいおりん")
  }

  test("含むかの判定（空の入力はすべてに当たる）") {
    assert(TextFold.contains("山田 タロウ", "たろう"))
    assert(TextFold.contains("Sales チーム", "ｓａｌｅｓ ちーむ"))
    assert(TextFold.contains("なんでも", "  "))
    assert(!TextFold.contains("山田 花子", "たろう"))
  }

  test("SQL の translate に渡す対は同じ長さ") {
    assertEquals(TextFold.Katakana.length, TextFold.Hiragana.length)
    assertEquals(TextFold(TextFold.Katakana), TextFold.Hiragana)
  }
}

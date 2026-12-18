package sbirds.shared

/** 最近使った絵文字の並び. */
class RecentEmojiListSpec extends munit.FunSuite {

  test("使ったものを先頭に置き、重なりを除いて Max 個までにする") {
    assertEquals(RecentEmojiList.push(List("👍", "🎉"), "🎉"), List("🎉", "👍"))
    val many = (1 to 30).toList.map(i => s":e$i:")
    assertEquals(RecentEmojiList.push(many, "👀").size, RecentEmojiList.Max)
    assertEquals(RecentEmojiList.push(many, "👀").head, "👀")
  }

  test("絵文字 1 つとカスタム絵文字の名前だけを覚える") {
    assertEquals(
      RecentEmojiList.clean(List("👍", "abc", ":ok_1:", ":A:", "👍👍", "", "<b>", ":x:")),
      List("👍", ":ok_1:")
    )
  }

  test("合わせるときはサーバーの分を先に") {
    assertEquals(RecentEmojiList.merge(List("🎉", "👍"), List("👀", "🎉")), List("🎉", "👍", "👀"))
  }
}

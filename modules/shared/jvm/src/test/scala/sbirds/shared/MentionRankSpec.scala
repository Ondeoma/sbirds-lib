package sbirds.shared

import java.util.UUID

/** メンションの候補の並べ替え. */
class MentionRankSpec extends munit.FunSuite {

  private case class P(id: UUID, name: String)
  private def p(n: String) = P(UUID.randomUUID(), n)
  private val (a, b, c, d, me) = (p("相沢"), p("佐藤"), p("田中"), p("たなべ"), p("自分"))
  private val all = List(a, b, c, d, me)
  private def sort(near: List[UUID], q: String = "") =
    MentionRank.sort(all, _.id, _.name, near, Some(me.id), q).map(_.name)

  test("近い人を渡された順で上に、ほかは元の順のまま、自分はいちばん下") {
    assertEquals(sort(List(c.id, b.id)), List("田中", "佐藤", "相沢", "たなべ", "自分"))
    assertEquals(sort(Nil), List("相沢", "佐藤", "田中", "たなべ", "自分"))
    // 近い人に自分がいても下にする. 候補にいない人・重なりは無視する
    assertEquals(sort(List(me.id, UUID.randomUUID(), d.id, d.id)), List("たなべ", "相沢", "佐藤", "田中", "自分"))
  }

  test("打った文字で名前が始まる人を、近い人の次に出す（表記ブレは吸収）") {
    assertEquals(sort(List(b.id), "タナ"), List("佐藤", "たなべ", "相沢", "田中", "自分"))
  }
}

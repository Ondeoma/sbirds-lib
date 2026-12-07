package sbirds.db

/** GapCursor・SeenWindow: 後からコミットされた行を取りこぼさない読み位置. */
class FeedCursorSpec extends munit.FunSuite {

  test("GapCursor: 見えなかった番号を覚え、後から見つかったら一度だけ配る") {
    val c0 = GapCursor(10)
    // 11 はまだコミットされていない（12・13 が先に見えた）
    val (c1, f1) = c0.advance(List(12L, 13L), 1000L)
    assertEquals(f1, Set(12L, 13L))
    assertEquals(c1.last, 13L)
    assertEquals(c1.pending, List(11L))
    // 次の読み取りで 11 が見えた. 12・13 は配り済みなので配らない
    val (c2, f2) = c1.advance(List(11L, 14L), 2000L)
    assertEquals(f2, Set(11L, 14L))
    assertEquals(c2.pending, Nil)
    val (_, f3) = c2.advance(List(11L, 12L), 3000L)
    assertEquals(f3, Set.empty[Long])
  }

  test("GapCursor: 埋まらないすき間（取り消されたトランザクション）は grace を過ぎたら忘れる") {
    val (c1, _) = GapCursor(0, graceMillis = 100).advance(List(2L), 1000L)
    assertEquals(c1.pending, List(1L))
    val (c2, _) = c1.advance(Nil, 1050L)
    assertEquals(c2.pending, List(1L))
    val (c3, _) = c2.advance(Nil, 1100L)
    assertEquals(c3.pending, Nil)
    assertEquals(c3.last, 2L)
  }

  test("GapCursor: 何も読めなければそのまま. 大量に番号が飛んだときは覚えない") {
    val (c1, f1) = GapCursor(5).advance(Nil, 0L)
    assertEquals((c1.last, c1.pending, f1), (5L, Nil, Set.empty[Long]))
    val (c2, _) = GapCursor(0, maxGaps = 3).advance(List(100L), 0L)
    assertEquals((c2.last, c2.pending), (100L, Nil))
    val (c3, _) = GapCursor(0, maxGaps = 3).advance(List(4L), 0L)
    assertEquals(c3.pending, List(1L, 2L, 3L))
  }

  test("GapCursor: 覚えるすき間が多すぎたら小さい番号から忘れる") {
    val (c1, _) = GapCursor(0, maxGaps = 3).advance(List(3L), 0L)
    val (c2, _) = c1.advance(List(6L), 0L)
    assertEquals(c2.pending, List(2L, 4L, 5L))
  }

  test("SeenWindow: 窓の中で読み直した行は一度だけ配り、窓を過ぎた印は忘れる") {
    val w0 = SeenWindow[String](100)
    val (w1, f1) = w0.advance(List("a", "b", "a"), 1000L)
    assertEquals(f1, List("a", "b"))
    val (w2, f2) = w1.advance(List("a", "b", "c"), 1050L)
    assertEquals(f2, List("c"))
    // 印は窓の 2 倍まで覚える
    val (w3, _) = w2.advance(Nil, 1300L)
    assertEquals(w3.seen.keySet, Set.empty[String])
  }
}

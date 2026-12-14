package sbirds.http

import sbirds.shared.FractionalIndex

import scala.util.Random

/** 並び順用の fractional index（sbirds.shared.FractionalIndex）. */
class FractionalIndexSpec extends munit.FunSuite {

  test("between は上下の間に入る") {
    val k1 = FractionalIndex.between(None, None)
    val k2 = FractionalIndex.after(Some(k1))
    val k0 = FractionalIndex.between(None, Some(k1))
    val km = FractionalIndex.between(Some(k1), Some(k2))
    assert(k0 < k1 && k1 < km && km < k2, List(k0, k1, km, k2).toString)
  }

  test("でたらめな位置に足しても、順序が保たれ、末尾に 0 が付かない") {
    val rnd = new Random(42)
    var keys = Vector.empty[String]
    for _ <- 1 to 2000 do {
      val i = rnd.nextInt(keys.size + 1)
      val k = FractionalIndex.between(if i == 0 then None else Some(keys(i - 1)), keys.lift(i))
      assert(!k.endsWith("0"), k)
      keys = keys.patch(i, Vector(k), 0)
    }
    assertEquals(keys, keys.sorted)
    assertEquals(keys.distinct.size, keys.size)
  }

  test("lo >= hi のときは lo の後ろに置く") {
    assert(FractionalIndex.between(Some("b"), Some("a")) > "b")
  }
}

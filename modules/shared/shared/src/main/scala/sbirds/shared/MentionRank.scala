package sbirds.shared

import java.util.UUID

/**
 * メンションの候補の並べ替え. 文脈で近い人（タスクの担当・最近コメントした人、スレッドの参加者など. サーバーが近い順に返す）を上に出す.
 * 近い人の中は渡された順、ほかの人は、打った文字で名前が始まる人を先にし、その中は元の順（名前順など）のまま. 自分はいちばん下.
 */
object MentionRank {

  def sort[A](xs: List[A],
              id: A => UUID,
              name: A => String,
              near: List[UUID],
              self: Option[UUID],
              q: String = ""): List[A] = {
    val rank = near.distinct.zipWithIndex.toMap
    val fq = TextFold(q.trim)
    def starts(a: A): Boolean = fq.nonEmpty && TextFold(name(a)).startsWith(fq)
    xs.zipWithIndex.sortBy { (a, i) =>
      val k = id(a)
      if (self.contains(k)) (3, 0, i)
      else rank.get(k).fold(if (starts(a)) (1, 0, i) else (2, 0, i))(r => (0, r, i))
    }.map(_._1)
  }
}

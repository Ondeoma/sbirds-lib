package sbirds.db

/**
 * 番号（bigserial）の順に読む変更履歴の読み位置（画面への知らせ（SSE）の配信など. smohua・skawau）.
 *
 * 複数のノード（とトランザクション）が同時に書くと、小さい番号の行が大きい番号の行より後にコミットされることがある
 * （読んだ時点ではまだ見えない）. 読んだ最大の番号だけを覚えると、その行を取りこぼす.
 * そこで、読んだ範囲のうち見えなかった番号（すき間）を grace の間だけ覚え、次から一緒に読み直す.
 * すき間は、取り消されたトランザクションやシーケンスのキャッシュで埋まらないこともあるので、grace を過ぎたら忘れる.
 *
 * {{{
 * // where id > ${c.last} or id = any(${c.pending.toArray}) order by id limit 1000
 * val (next, fresh) = c.advance(rows.map(_.id), now)   // fresh: 初めて読んだ番号（これだけを配る）
 * }}}
 *
 * gaps は すき間の番号 → 忘れる時刻（ミリ秒）. maxGaps より多いすき間は覚えない（一度に大量の番号が飛んだとき. 読み直しを重くしない）.
 */
final case class GapCursor(last: Long,
                           gaps: Map[Long, Long] = Map.empty,
                           graceMillis: Long = GapCursor.DefaultGraceMillis,
                           maxGaps: Int = GapCursor.DefaultMaxGaps) {

  /** 読み直すすき間の番号（小さい順）. */
  def pending: List[Long] = gaps.keys.toList.sorted

  /** 読んだ番号（新しい行と、すき間から見つかった行）を反映する. 戻り値の 2 つ目は、初めて読んだ番号（重複を除く）. */
  def advance(ids: Seq[Long], nowMillis: Long): (GapCursor, Set[Long]) = {
    val seen = ids.toSet
    val fresh = seen.filter(id => id > last || gaps.contains(id))
    val top = (last +: ids).max
    val missing = if top - last - 1 > maxGaps then Nil else (last + 1 until top).filterNot(seen.contains)
    val kept = (gaps -- seen).filter(_._2 > nowMillis)
    val added = missing.map(_ -> (nowMillis + graceMillis))
    val all = kept ++ added
    // 覚えすぎたら古い（小さい）番号から忘れる
    val capped = if all.size > maxGaps then all.toList.sortBy(-_._1).take(maxGaps).toMap else all
    (copy(last = top, gaps = capped), fresh)
  }
}

object GapCursor {

  /** すき間を覚えておく時間の既定（30 秒. これより長くかかるトランザクションの行は取りこぼしうる）. */
  val DefaultGraceMillis: Long = 30_000L

  val DefaultMaxGaps: Int = 1000
}

/**
 * 時刻の窓で読み直す一覧の、配り済みの印（通知の表など、番号が UUID で順に並ばないもの）.
 * 「at が now() − 窓 より新しい行」を毎回読み、ここで初めての行だけを配る. 印は窓（と少しの余裕）を過ぎたら忘れる.
 * 窓より長くかかったトランザクションの行は取りこぼしうる.
 */
final case class SeenWindow[K](windowMillis: Long, seen: Map[K, Long] = Map.empty[K, Long]) {

  /** 読んだ鍵を反映する. 戻り値の 2 つ目は、初めて読んだ鍵（読んだ順. 重複を除く）. */
  def advance(keys: Seq[K], nowMillis: Long): (SeenWindow[K], List[K]) = {
    val fresh = keys.distinct.filterNot(seen.contains).toList
    // 読み直す窓より少し長く覚える（時計のずれ・読むまでの遅れの分）
    val until = nowMillis + windowMillis * 2
    val kept = seen.filter(_._2 > nowMillis) ++ fresh.map(_ -> until)
    (copy(seen = kept), fresh)
  }
}

package sbirds.http

import cats.effect.*

/** 鍵（利用者・公開リンクなど）ごとに、同時に動かす処理の数を limit までにする（ノードのメモリで数える. 空きが無ければ待たない）. */
final class KeyedGate[K](limit: Int) {
  private val running = Ref.unsafe[IO, Map[K, Int]](Map.empty)

  /** いま数えている数（テスト・メトリクス用）. */
  def inUse(k: K): IO[Int] = running.get.map(_.getOrElse(k, 0))

  /** 空きがあれば run、なければ busy. */
  def guard[A](k: K)(busy: => IO[A])(run: => IO[A]): IO[A] =
    IO.uncancelable(poll =>
      running.modify { m =>
        val n = m.getOrElse(k, 0)
        if n >= limit then (m, false) else (m.updated(k, n + 1), true)
      }.flatMap(ok =>
        if !ok then poll(busy)
        else poll(run).guarantee(running.update(_.updatedWith(k)(_.map(_ - 1).filter(_ > 0))))
      )
    )

  /** 空きがあれば io を動かして Some、なければ動かさずに None. */
  def tryRun[A](k: K)(io: => IO[A]): IO[Option[A]] = guard(k)(IO.pure(None))(io.map(Some(_)))
}

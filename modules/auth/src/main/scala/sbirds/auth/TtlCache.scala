package sbirds.auth

import cats.effect.*
import cats.syntax.all.*

import scala.concurrent.duration.*

/**
 * 短い間だけ値を覚えておく（ノードごと. 依存の少ない auth に置く）. 覚えるのは ttl のあいだで、数が max を超えたら、まとめて忘れる.
 * 忘れる（forget・clear）たびに世代を進め、忘れる前に読み始めた値は書き戻さない（変更の直後に、変更前の値が覚え直されないように）.
 */
final class TtlCache[K, V](ttl: FiniteDuration, max: Int = 1000) {
  // (世代, 鍵 → (期限のミリ秒, 値))
  private val state = Ref.unsafe[IO, (Long, Map[K, (Long, V)])]((0L, Map.empty))

  /** 覚えていればそれを、なければ load して覚える. */
  def get(key: K)(load: => IO[V]): IO[V] =
    IO.realTime.map(_.toMillis).flatMap { now =>
      state.get.flatMap { (gen, m) =>
        m.get(key) match {
          case Some((exp, v)) if exp > now => IO.pure(v)
          case _ =>
            load.flatTap(v =>
              state.update { (g, cur) =>
                if g != gen then (g, cur)
                else {
                  val live = cur.filter((_, x) => x._1 > now)
                  (g, (if live.size >= max then Map.empty else live).updated(key, (now + ttl.toMillis, v)))
                }
              }
            )
        }
      }
    }

  /** 覚えている値のうち、keys にあるもの（まとめて問い合わせる前に、覚えていないものを選ぶとき）. */
  def lookup(keys: Iterable[K]): IO[Map[K, V]] =
    (IO.realTime.map(_.toMillis), state.get).flatMapN { (now, s) =>
      IO.pure(keys.flatMap(k => s._2.get(k).filter(_._1 > now).map(k -> _._2)).toMap)
    }

  /** まとめて覚える（lookup の後に、まとめて問い合わせた結果を）. */
  def putAll(values: Map[K, V]): IO[Unit] =
    IO.realTime.map(_.toMillis).flatMap { now =>
      state.update { (g, cur) =>
        val live = cur.filter((_, x) => x._1 > now)
        (
          g,
          (if live.size + values.size > max then Map.empty else live) ++ values.view.mapValues((now + ttl.toMillis, _))
        )
      }
    }

  def forget(key: K): IO[Unit] = state.update((g, m) => (g + 1, m - key))

  /** 当てはまる鍵を忘れる. */
  def forgetWhere(p: K => Boolean): IO[Unit] = state.update((g, m) => (g + 1, m.filterNot((k, _) => p(k))))

  def clear: IO[Unit] = state.update((g, _) => (g + 1, Map.empty))
}

object TtlCache {
  def create[K, V](ttl: FiniteDuration, max: Int = 1000): IO[TtlCache[K, V]] = IO(new TtlCache[K, V](ttl, max))
}

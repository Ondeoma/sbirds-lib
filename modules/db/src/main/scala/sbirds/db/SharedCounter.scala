package sbirds.db

import cats.effect.*
import doobie.*
import doobie.implicits.*

import scala.concurrent.duration.*

/**
 * 全ノードで共有する回数（表 rate_counter）. ノードのメモリで数えると、複数台の構成では上限がノードの数だけ増えるので、
 * 総当たりを防ぐ数え方（パスワードの失敗など）はこちらで数える. 窓は最初に数えたときから window の間（固定の窓）.
 * 表は各サービスのマイグレーションで作る:
 * {{{
 * create table rate_counter (
 *   key        text primary key,
 *   window_end timestamptz not null,
 *   n          int not null
 * );
 * }}}
 * 窓の過ぎた行は purge で消す（定期的な処理から呼ぶ）.
 */
final class SharedCounter(xa: Transactor[IO]) {

  /** key を 1 回数え、今の窓の回数を返す. */
  def hit(key: String, window: FiniteDuration): IO[Int] = {
    val ms = window.toMillis
    sql"""insert into rate_counter (key, window_end, n) values ($key, now() + make_interval(secs => $ms / 1000.0), 1)
          on conflict (key) do update set
            n = case when rate_counter.window_end <= now() then 1 else rate_counter.n + 1 end,
            window_end = case when rate_counter.window_end <= now() then excluded.window_end else rate_counter.window_end end
          returning n""".query[Int].unique.transact(xa)
  }

  /** 今の窓の回数（数えない. 窓が過ぎていれば 0）. */
  def count(key: String): IO[Int] =
    sql"select n from rate_counter where key = $key and window_end > now()".query[Int].option.transact(xa).map(
      _.getOrElse(0)
    )

  /** 数え直す（成功したときなど）. */
  def reset(key: String): IO[Unit] = sql"delete from rate_counter where key = $key".update.run.transact(xa).void

  /** 窓の過ぎた行を消す. */
  def purge: IO[Int] = sql"delete from rate_counter where window_end <= now()".update.run.transact(xa)
}

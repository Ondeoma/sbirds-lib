package sbirds.db

import cats.effect.IO
import cats.syntax.all.*

import java.util.UUID
import scala.concurrent.duration.*

/**
 * 画面への知らせ（SSE）のために、変更履歴と通知を定期的に DB で確かめる繰り返し.
 * 各ノードが every ごとに読み、初めて見たものだけを渡す（ノードどうしの連絡は不要. DB がどのノードの変更も持っているため）.
 *  - 変更履歴（番号の順）: 読み位置（GapCursor）のすき間も読み直す（番号の順にコミットされるとは限らないため）
 *  - 通知（番号が UUID で順に並ばない）: 直近の window の間のものを読み直す（SeenWindow）
 * 読むのに失敗したら onError に渡し、読み位置を変えずに続ける. 起動前のものは渡さない.
 */
object FeedLoop {

  /** 通知を読み直す窓の既定（これより長くかかったトランザクションの通知は、画面の定期の読み直しで追いつく）. */
  val NotifyWindow: FiniteDuration = 60.seconds

  /**
   * @param latest    いまの最大の番号（ここから後を読む）
   * @param after     読み位置より後と、すき間の番号の変更（`where id > last or id = any(pending)`）
   * @param id        変更の番号
   * @param notified  直近の window の間の通知（通知の ID, 受け取る人）
   * @param onEvents  初めて見た変更（空では呼ばない）
   * @param onNotified 新しい通知を受け取る人（重複を除く）
   */
  def run[E](
    every: FiniteDuration,
    latest: IO[Long],
    after: (Long, List[Long]) => IO[List[E]],
    id: E => Long,
    notified: FiniteDuration => IO[List[(UUID, UUID)]],
    window: FiniteDuration =
      NotifyWindow)(onEvents: List[E] => IO[Unit], onNotified: List[UUID] => IO[Unit], onError: Throwable => IO[Unit])
    : IO[Nothing] = {
    def step(cursor: GapCursor, seen: SeenWindow[UUID]): IO[(GapCursor, SeenWindow[UUID])] =
      for {
        evs <- after(cursor.last, cursor.pending)
        now <- IO.realTime.map(_.toMillis)
        (nextCursor, fresh) = cursor.advance(evs.map(id), now)
        newEvs = evs.filter(e => fresh.contains(id(e)))
        _ <- onEvents(newEvs).whenA(newEvs.nonEmpty)
        ns <- notified(window)
        (nextSeen, freshNs) = seen.advance(ns.map(_._1), now)
        ids = freshNs.toSet
        users = ns.filter(n => ids.contains(n._1)).map(_._2).distinct
        _ <- onNotified(users).whenA(users.nonEmpty)
      } yield (nextCursor, nextSeen)
    def go(cursor: GapCursor, seen: SeenWindow[UUID]): IO[Nothing] =
      IO.sleep(every) *> step(cursor, seen).handleErrorWith(e => onError(e).as((cursor, seen))).flatMap(go(_, _))
    // 起動前の通知は渡さない（窓の中にあるものを配り済みにしておく）
    (latest, notified(window), IO.realTime.map(_.toMillis)).flatMapN((start, ns, now) =>
      go(GapCursor(start), SeenWindow[UUID](window.toMillis).advance(ns.map(_._1), now)._1)
    )
  }
}

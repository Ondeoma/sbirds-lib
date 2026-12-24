package sbirds.http

import cats.effect.*
import cats.effect.std.Queue
import cats.syntax.all.*
import fs2.Stream

import java.util.UUID

/**
 * つないでいる画面（SSE）への配信. 接続ごとに上限付きのキューを持ち、あふれたら捨てる
 * （受け取らない接続があっても、ほかの人への配信を止めない. 画面はつなぎ直したとき・定期的に読み直して追いつく）.
 * 利用者ごとの接続の数にも上限がある.
 */
final class FeedHub[A] private (subs: Ref[IO, Map[Long, (UUID, Queue[IO, A])]],
                                ids: Ref[IO, Long],
                                maxPerUser: Int,
                                queueSize: Int) {

  /** すべての接続に届ける. */
  def publish(item: A): IO[Unit] = subs.get.flatMap(_.values.toList.traverse_(_._2.tryOffer(item)))

  /** この人の接続だけに届ける. */
  def publishTo(user: UUID, item: A): IO[Unit] =
    subs.get.flatMap(_.values.toList.traverse_((u, q) => q.tryOffer(item).whenA(u == user)))

  /** つないでいる人（重複を除く）. */
  def users: IO[Set[UUID]] = subs.get.map(_.values.map(_._1).toSet)

  /**
   * 購読する. 接続が多すぎれば None.
   * 数えるのは流れが動いている間だけ（応答を作る途中で失敗しても、数が残らない）. 確かめてから動き出すまでに
   * ほかの接続で上限に達していたら、流れは何も出さずに終わる.
   */
  def subscribe(user: UUID): IO[Option[Stream[IO, A]]] =
    subs.get.map(m => Option.when(count(m, user) < maxPerUser)(stream(user)))

  private def count(m: Map[Long, (UUID, Queue[IO, A])], user: UUID): Int = m.values.count(_._1 == user)

  private def stream(user: UUID): Stream[IO, A] =
    Stream.bracket(
      (Queue.dropping[IO, A](queueSize), ids.getAndUpdate(_ + 1)).flatMapN((q, id) =>
        subs.modify(m =>
          if count(m, user) >= maxPerUser then (m, None) else (m.updated(id, user -> q), Some(id -> q))
        )
      )
    )(_.traverse_((id, _) => subs.update(_ - id))).flatMap(
      _.fold(Stream.empty)((_, q) => Stream.fromQueueUnterminated(q))
    )
}

object FeedHub {

  /** 利用者ごとの接続の数の上限の既定. */
  val MaxPerUser = 20

  def apply[A](maxPerUser: Int = MaxPerUser, queueSize: Int = 1024): IO[FeedHub[A]] =
    (Ref.of[IO, Map[Long, (UUID, Queue[IO, A])]](Map.empty), Ref.of[IO, Long](0L))
      .mapN(new FeedHub(_, _, maxPerUser, queueSize))
}

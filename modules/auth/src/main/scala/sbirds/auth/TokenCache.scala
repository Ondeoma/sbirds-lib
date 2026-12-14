package sbirds.auth

import cats.effect.*

import scala.concurrent.duration.*

/**
 * 期限つきの値（発行元が期限を決めるアクセストークン・ツールの一覧など）を覚える. 期限の margin 前までは使い回し、
 * それより近ければ発行し直す（max 件を超えたら、まとめて忘れる）.
 */
final class TokenCache[K, V](margin: FiniteDuration = 5.minutes, max: Int = 1000) {
  // 鍵 → (期限のミリ秒, 値)
  private val ref = Ref.unsafe[IO, Map[K, (Long, V)]](Map.empty)

  /** 覚えていればそれを、なければ issue で発行して覚える（issue は値と期限〈エポックからのミリ秒〉を返す. 失敗は覚えない）. */
  def get[E](key: K)(issue: => IO[Either[E, (V, Long)]]): IO[Either[E, V]] =
    IO.realTime.map(_.toMillis).flatMap { now =>
      ref.get.map(_.get(key).filter(_._1 - margin.toMillis > now)).flatMap {
        case Some((_, v)) => IO.pure(Right(v))
        case None =>
          issue.flatMap {
            case Right((v, exp)) =>
              ref.update(m => (if m.size >= max then Map.empty else m).updated(key, (exp, v))).as(Right(v))
            case Left(e) => IO.pure(Left(e))
          }
      }
    }

  /** 失敗を例外で返す issue（値と、今からの有効な長さ）のとき. */
  def getOrIssue(key: K)(issue: => IO[(V, FiniteDuration)]): IO[V] =
    get[Nothing](key)(issue.flatMap((v, d) => IO.realTime.map(now => Right((v, (now + d).toMillis))))).map(_.merge)

  /** 当てはまるものを忘れる（秘密を変えた・消したとき）. */
  def forget(p: K => Boolean): IO[Unit] = ref.update(_.filterNot((k, _) => p(k)))
}

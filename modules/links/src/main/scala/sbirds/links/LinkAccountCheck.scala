package sbirds.links

import cats.effect.*
import cats.syntax.all.*
import sbirds.db.{JobLock, Periodic}
import sbirds.shared.LibErrorCode

import java.util.UUID
import scala.concurrent.duration.*

/**
 * 保存した連携のトークンの持ち主の確認（v0.5.30 より前に、別のアカウントで許可したトークンが混ざって保存されていたときの片付け）.
 * 連携先ごとに LinkClient.verifyStored を呼ぶ. 相手に届かない・古い版で入口が無いときは、その連携先では何も消さない.
 * 各サービスは Main で `LinkAccountCheck.run(links, tokens.subOf(_), Some(lock)).background` のように動かす.
 */
object LinkAccountCheck {

  /** 全ての連携先で 1 回ずつ確かめる（消した数）. 1 つの連携先の失敗で、ほかを止めない. */
  def once(links: List[LinkClient], subOf: UUID => IO[Option[String]]): IO[Int] =
    links.traverse(l =>
      l.verifyStored(subOf).handleErrorWith(e =>
        sbirds.observe.Log.report(
          LibErrorCode.LinkCheckFailed,
          s"provider=${l.provider} ${e.getClass.getSimpleName}",
          e
        )
          .as(0)
      )
    ).map(_.sum)

  /**
   * 保存したトークンを 1 件ずつ確かめ、持ち主（owner. 相手の /oauth/whoami）の sub が、連携を始めた利用者の sub（expected）と
   * 違うものを remove（相手で失効させて、こちらで消す）する. 消した数を返す. LinkClient を使わずに自分で連携しているサービスも使う.
   * 相手が古い版で入口が無い・届かない（Owner.Unknown）ときは、そこで止めて何も消さない. 開けないトークン・sub の分からない利用者は飛ばす.
   * 消したら SBL-1009 を describe（連携先・利用者. トークンは入れない）付きでログに出す.
   */
  def verifyAll[A](items: List[A],
                   token: A => IO[Option[String]],
                   expected: A => IO[Option[String]],
                   owner: String => IO[LinkClient.Owner],
                   remove: (A, String) => IO[Unit],
                   describe: A => String): IO[Int] = {
    def loop(rest: List[A], removed: Int): IO[Int] = rest match {
      case Nil => IO.pure(removed)
      case a :: tail =>
        (token(a), expected(a)).flatMapN {
          case (Some(t), Some(e)) =>
            owner(t).flatMap {
              case LinkClient.Owner.Unknown => IO.pure(removed)
              case LinkClient.Owner.Sub(s) if s != e =>
                remove(a, t) *> sbirds.observe.Log.report(LibErrorCode.LinkStoredMismatch, describe(a)) *>
                  loop(tail, removed + 1)
              case _ => loop(tail, removed)
            }
          case _ => loop(tail, removed)
        }
    }
    loop(items, 0)
  }

  /**
   * 起動から initialDelay の後に確かめ、以後 every ごとに確かめる（キャンセルされるまで終わらない）.
   * lock を渡すと、全ノードを通して every に 1 回だけ動かす（1 時間ごとにリースを見て、空いていれば取って動かす.
   * ノードが止まってもほかのノードが引き継ぐ）.
   */
  def run(links: List[LinkClient],
          subOf: UUID => IO[Option[String]],
          lock: Option[JobLock] = None,
          initialDelay: FiniteDuration = 2.minutes,
          every: FiniteDuration = 24.hours): IO[Nothing] =
    if links.isEmpty then IO.never else schedule(lock, initialDelay, every)(once(links, subOf))

  /**
   * check を起動から initialDelay の後と、以後 every ごとに動かす（lock があれば全ノードを通して every に 1 回. name はリースの名前）.
   * 自前で連携しているサービス向け.
   */
  def schedule(lock: Option[JobLock],
               initialDelay: FiniteDuration = 2.minutes,
               every: FiniteDuration = 24.hours,
               name: String = "link-account-check")(check: IO[Int]): IO[Nothing] =
    lock match {
      case None => Periodic.run(initialDelay, every, LibErrorCode.LinkCheckFailed)(check)
      case Some(l) =>
        Periodic.run(initialDelay, every.min(1.hour), LibErrorCode.LinkCheckFailed)(
          l.once(name, every)(check.void)
        )
    }
}

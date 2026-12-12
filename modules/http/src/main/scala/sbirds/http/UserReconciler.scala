package sbirds.http

import cats.data.EitherT
import cats.effect.*
import cats.syntax.all.*
import org.http4s.client.Client
import sbirds.auth.{IdpDirectory, IdpStatus, OidcClient, UserEventHandler}
import sbirds.db.{JobLock, Periodic}
import sbirds.observe.Log
import sbirds.shared.LibErrorCode

import scala.concurrent.duration.*

/**
 * IdP（sruru）との利用者の照らし合わせ（知らせの取りこぼしの保険）.
 * サービスの利用者の sub を `IdpDirectory.MaxStatusBatch`（500）件ずつ `IdpDirectory.status` で問い合わせ、
 * revoked は `handler.revoked`、active は `handler.restored` を呼ぶ. unknown は何もしない（sub の作り方を変えたときに全員を止めないため）.
 * 問い合わせが 1 つでも失敗したら（つながらない・5xx・時間切れ・形の誤り）、その回は何もせず、SBL-9402 でログに出す.
 *
 * subs はサービスの利用者の sub の一覧（OIDC でログインした人だけ. 手元のログインの人は除く）.
 * active の人には毎回 restored を呼ぶので、handler は印が無ければ何もしないようにする.
 */
final class UserReconciler(directory: IdpDirectory,
                           subs: IO[List[String]],
                           handler: UserEventHandler,
                           batchSize: Int = IdpDirectory.MaxStatusBatch) {

  /** 1 回分の照らし合わせ. 問い合わせに失敗したら skipped（handler は 1 度も呼ばない）. */
  def runOnce: IO[UserReconciler.Result] =
    subs.map(_.distinct).flatMap { all =>
      all.grouped(math.max(1, batchSize)).toList.traverse(b => EitherT(directory.status(b))).value.flatMap {
        case Left(e) =>
          Log.report(LibErrorCode.IdpStatusFailed, e.toString, e).as(UserReconciler.Result.Skipped)
        case Right(maps) =>
          val statuses = maps.flatMap(_.toList)
          statuses.traverse((sub, st) => one(sub, st)).map(_.combineAll).flatTap(r =>
            Log.println(
              s"[idp-reconcile] ${all.size} 人: revoked ${r.revoked}・active ${r.restored}・unknown ${r.unknown}・失敗 ${r.failed}"
            )
          )
      }
    }

  /** 1 人分. handler の失敗はログに出して、ほかの人は続ける. */
  private def one(sub: String, st: IdpStatus): IO[UserReconciler.Result] = {
    val call = st match {
      case IdpStatus.Revoked(reason) => handler.revoked(sub, reason).as(UserReconciler.Result(revoked = 1))
      case IdpStatus.Active => handler.restored(sub).as(UserReconciler.Result(restored = 1))
      case IdpStatus.Unknown => IO.pure(UserReconciler.Result(unknown = 1))
    }
    call.handleErrorWith(e =>
      Log.report(LibErrorCode.UserReconcileFailed, s"sub=$sub $st", e).as(UserReconciler.Result(failed = 1))
    )
  }

  /**
   * 全ノードを通して every に 1 回だけ runOnce を動かす（job_lock の名前は lockName）. キャンセルされるまで終わらない.
   * 各ノードは check ごとにリースを確かめ、空いていたノードだけが動かす（動かしたノードが止まっても、ほかのノードが引き継ぐ）.
   */
  def daily(lock: JobLock,
            lockName: String = UserReconciler.LockName,
            every: FiniteDuration = 23.hours,
            check: FiniteDuration = 1.hour,
            initialDelay: FiniteDuration = 10.minutes): IO[Nothing] =
    Periodic.run(initialDelay, check, LibErrorCode.UserReconcileFailed)(lock.once(lockName, every)(runOnce.void))
}

object UserReconciler {

  /** job_lock の名前. */
  val LockName = "idp-reconcile"

  /** 1 回分の結果（人数）. skipped は問い合わせに失敗して何もしなかった回. */
  final case class Result(revoked: Int = 0,
                          restored: Int = 0,
                          unknown: Int = 0,
                          failed: Int = 0,
                          skipped: Boolean = false)

  object Result {
    val Skipped: Result = Result(skipped = true)

    given cats.Monoid[Result] = cats.Monoid.instance(
      Result(),
      (a, b) =>
        Result(
          a.revoked + b.revoked,
          a.restored + b.restored,
          a.unknown + b.unknown,
          a.failed + b.failed,
          a.skipped || b.skipped
        )
    )
  }

  /**
   * Main でつなぐとき（1 日 1 回. 全ノードで 1 つだけ）:
   * {{{
   * UserReconciler.daily(lock, directory, handler)(users.oidcSubs).background
   * }}}
   */
  def daily(lock: JobLock, directory: IdpDirectory, handler: UserEventHandler)(subs: IO[List[String]]): IO[Nothing] =
    new UserReconciler(directory, subs, handler).daily(lock)

  /**
   * OIDC を使うときだけ daily を動かす（無ければすぐ終わる IO.unit. OIDC が無いと問い合わせは常に失敗になるため）.
   * IdP への問い合わせ先は oidc の設定（issuer・client_id）から作る. Main の裏の処理の一覧に足すか、`.background` で動かす:
   * {{{
   * UserReconciler.optional(oidc, http, lock, idpEvents)(users.oidcSubs).background
   * }}}
   */
  def optional(oidc: Option[OidcClient], http: Client[IO], lock: JobLock, handler: UserEventHandler)(
    subs: IO[List[String]]): IO[Unit] =
    oidc.fold(IO.unit)(c => daily(lock, new IdpDirectory(http, Some(c.config)), handler)(subs).void)
}

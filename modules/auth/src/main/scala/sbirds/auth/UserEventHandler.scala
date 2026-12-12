package sbirds.auth

import cats.effect.IO
import io.circe.Json

/**
 * IdP（sruru）で利用者が使えなくなった・戻ったときの、サービスの処理（サービスが実装する）.
 * 知らせ（`UserEventRoutes`）と 1 日 1 回の照らし合わせ（`UserReconciler`）の両方から呼ばれる.
 * 同じ知らせの送り直しや、照らし合わせで毎日呼ばれるので、何度呼ばれても同じ結果になるようにする
 * （例: `update users set idp_revoked_at = now() where sub = ? and idp_revoked_at is null`）.
 * 知らない sub（まだログインしていない人）は何もしない.
 */
trait UserEventHandler {

  /** 止める（IdP で止めた印を付け、画面のセッションを消す. トークンは消さず、使うたびに印を見て断る）. reason は `UserEvents.Reasons` のどれか. */
  def revoked(sub: String, reason: String): IO[Unit]

  /** 戻す（IdP で止めた印だけを外す. 管理者が手で止めた分は残す）. user-updated の知らせと、照らし合わせの active で呼ぶ. */
  def restored(sub: String): IO[Unit]

  /** 使える人の値（名前・メールアドレスなど）が変わった. restored の後に呼ぶ. 既定は何もしない. */
  def updated(sub: String, claims: Json): IO[Unit] = IO.unit
}

object UserEventHandler {

  /** 知らせに合わせて handler を呼ぶ（Updated: restored → updated. Revoked: revoked）. */
  def dispatch(handler: UserEventHandler, event: UserEvent): IO[Unit] = event match {
    case UserEvent.Updated(sub, claims) => handler.restored(sub) *> handler.updated(sub, claims)
    case UserEvent.Revoked(sub, reason) => handler.revoked(sub, reason)
  }
}

package sbirds.links

import cats.effect.*
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import sbirds.db.AccountSql

import java.time.Instant
import java.util.UUID

/** 連携する兄弟のサービスの、ユーザーごとのトークンと、認可の途中の state（テーブル integration_token など. マイグレーションは各サービス）. テストでは継いで DB を使わない版にできる. */
class IntegrationTokenStore(xa: Transactor[IO]) {

  private def tx[A](c: ConnectionIO[A]): IO[A] = c.transact(xa)

  def saveState(state: String,
                userId: UUID,
                provider: String,
                verifier: String,
                returnTo: String,
                expires: Instant): IO[Unit] = tx(
    sql"""insert into integration_state (state, user_id, provider, code_verifier, return_to, expires_at)
          values ($state, $userId, $provider, $verifier, $returnTo, $expires)""".update.run *>
      sql"delete from integration_state where expires_at < now()".update.run.void
  )

  /** state を取り出す（一度だけ。期限切れなら None）。(ユーザー, code_verifier, 戻り先) */
  def takeState(state: String, provider: String): IO[Option[(UUID, String, String)]] = tx(
    sql"""delete from integration_state where state = $state and provider = $provider and expires_at > now()
          returning user_id, code_verifier, return_to""".query[(UUID, String, String)].option
  )

  /**
   * 利用者の IdP（sruru）の sub（LinkSite.subOf・LinkAccountCheck に渡す. 利用者の表は同じ DB の app_user.
   * 表の形が違うサービスは sql を渡す）.
   */
  def subOf(uid: UUID, sql: AccountSql = AccountSql()): IO[Option[String]] = tx(sql.subOf(uid))

  def saveToken(userId: UUID, provider: String, tokenEnc: String): IO[Unit] = tx(
    sql"""insert into integration_token (user_id, provider, token_enc) values ($userId, $provider, $tokenEnc)
          on conflict (user_id, provider) do update set token_enc = excluded.token_enc, created_at = now()""".update.run.void
  )

  def token(userId: UUID, provider: String): IO[Option[String]] = tx(
    sql"select token_enc from integration_token where user_id = $userId and provider = $provider".query[String].option
  )

  def deleteToken(userId: UUID, provider: String): IO[Unit] =
    tx(sql"delete from integration_token where user_id = $userId and provider = $provider".update.run.void)

  /** その連携先の、保存しているトークン（利用者, 暗号化した値）の一覧（持ち主の確認で使う）. */
  def tokens(provider: String): IO[List[(UUID, String)]] = tx(
    sql"select user_id, token_enc from integration_token where provider = $provider order by user_id"
      .query[(UUID, String)].to[List]
  )

  /** 値が tokenEnc のままなら消す（確かめている間に連携し直したトークンは消さない）. */
  def deleteTokenIf(userId: UUID, provider: String, tokenEnc: String): IO[Unit] = tx(
    sql"delete from integration_token where user_id = $userId and provider = $provider and token_enc = $tokenEnc"
      .update.run.void
  )
}

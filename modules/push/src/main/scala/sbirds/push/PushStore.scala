package sbirds.push

import cats.effect.*
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*

import java.util.UUID

/**
 * プッシュ通知の購読と VAPID の鍵（テーブル push_subscription・push_config. マイグレーションは db モジュール）.
 * keepOwner: true（既定）なら、別のユーザーがすでに購読している端末（endpoint）を上書きしない（乗っ取りを防ぐ）.
 * maxPerUser: ユーザーごとの購読の上限（既定は 20. 古いものから消す. None なら数えない）.
 */
final class PushStore(xa: Transactor[IO],
                      keepOwner: Boolean = true,
                      maxPerUser: Option[Int] = Some(PushStore.DefaultMaxPerUser)) {

  private def tx[A](c: ConnectionIO[A]): IO[A] = c.transact(xa)

  /** VAPID の鍵. なければ作って保存する（複数ノードで同時に起動しても1つに決まる）. */
  def vapidKeys: IO[VapidKeys] = {
    val fresh = WebPush.generateKeys()
    tx(
      sql"""insert into push_config (id, vapid_public, vapid_private) values (1, ${fresh.publicKey}, ${fresh.privateKey})
            on conflict (id) do nothing""".update.run *>
        sql"select vapid_public, vapid_private from push_config where id = 1".query[(String, String)].unique
    ).map(VapidKeys.apply.tupled)
  }

  def subscribe(userId: UUID, s: Subscription, userAgent: Option[String]): IO[Unit] = {
    val insert =
      sql"""insert into push_subscription (id, user_id, endpoint, p256dh, auth, user_agent) values (${UUID.randomUUID()}, $userId, ${s.endpoint}, ${s.p256dh}, ${s.auth}, $userAgent)"""
    val upsert =
      if (keepOwner)
        insert ++
          fr"""on conflict (endpoint) do update set p256dh = excluded.p256dh, auth = excluded.auth, user_agent = excluded.user_agent, created_at = now()
          where push_subscription.user_id = excluded.user_id"""
      else
        insert ++
          fr"""on conflict (endpoint) do update set user_id = excluded.user_id, p256dh = excluded.p256dh, auth = excluded.auth,
            user_agent = excluded.user_agent, created_at = now()"""
    val limit = maxPerUser.fold(().pure[ConnectionIO])(n =>
      sql"""delete from push_subscription where user_id = $userId and id not in
            (select id from push_subscription where user_id = $userId order by created_at desc limit $n)""".update.run.void
    )
    tx(upsert.update.run *> limit)
  }

  def unsubscribe(userId: UUID, endpoint: String): IO[Unit] =
    tx(sql"delete from push_subscription where user_id = $userId and endpoint = $endpoint".update.run.void)

  def forUser(userId: UUID): IO[List[Subscription]] =
    tx(sql"select endpoint, p256dh, auth from push_subscription where user_id = $userId".query[Subscription].to[List])

  def count(userId: UUID): IO[Int] =
    tx(sql"select count(*) from push_subscription where user_id = $userId".query[Int].unique)

  /** プッシュのサービスが「もう無い」と答えた購読を消す. */
  def remove(endpoint: String): IO[Unit] =
    tx(sql"delete from push_subscription where endpoint = $endpoint".update.run.void)

  def touch(endpoint: String): IO[Unit] =
    tx(sql"update push_subscription set last_used_at = now() where endpoint = $endpoint".update.run.void)
}

object PushStore {

  /** ユーザーごとの購読の上限の既定. */
  val DefaultMaxPerUser: Int = 20
}

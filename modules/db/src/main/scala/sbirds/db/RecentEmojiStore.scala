package sbirds.db

import sbirds.shared.{RecentEmojiList, RecentEmojiReq}

import cats.effect.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*

import java.util.UUID

/**
 * 最近使った絵文字（利用者ごと. 絵文字の選択画面の「最近」. 端末をまたいで同じものを出す）. 規則は RecentEmojiList.
 * 表は各サービスのマイグレーションで作る:
 * {{{
 * create table user_recent_emoji (
 *   user_id    uuid primary key references app_user(id) on delete cascade,
 *   emojis     text[] not null default '{}',
 *   updated_at timestamptz not null default now()
 * );
 * }}}
 */
final class RecentEmojiStore(xa: Transactor[IO]) {

  def list(userId: UUID): IO[List[String]] =
    sql"select emojis from user_recent_emoji where user_id = $userId".query[List[String]].option.transact(xa)
      .map(_.getOrElse(Nil))

  /** 使った絵文字を先頭に置くか（emoji）、端末に覚えていた分を後ろに足して（emojis）、今の並びを返す. */
  def update(userId: UUID, r: RecentEmojiReq): IO[List[String]] = (for {
    cur <- sql"select emojis from user_recent_emoji where user_id = $userId for update".query[List[String]].option
    base = cur.getOrElse(Nil)
    next = r.emoji.fold(RecentEmojiList.merge(base, r.emojis))(RecentEmojiList.push(base, _))
    _ <- sql"""insert into user_recent_emoji (user_id, emojis, updated_at) values ($userId, $next, now())
               on conflict (user_id) do update set emojis = excluded.emojis, updated_at = now()""".update.run
  } yield next).transact(xa)
}

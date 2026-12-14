package sbirds.db

import cats.effect.*
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.circe.jsonb.implicits.*
import doobie.postgres.implicits.*
import io.circe.Json

import java.time.Instant
import java.util.UUID

/**
 * 監査ログの表の SQL（`IdpRevokeSql`・`SessionSql` と同じく、表・列の名前を渡す）.
 * 表の形: `id bigserial, at timestamptz default now(), actor_id uuid, via text, action text, target text, detail jsonb`
 * （scope を渡すと、その列〈vault_id・project_id など〉も書き、絞り込みに使う）. 操作した人は users の表から名前とアイコンを引く.
 *
 * @param table  監査ログの表
 * @param users  利用者の表（id・name・avatar_url）
 * @param scope  操作の対象をまとめる列（金庫・プロジェクトなど. 無ければ None）
 */
final case class AuditLog(table: String = "audit_log", users: String = "app_user", scope: Option[String] = None) {
  (List(table, users) ++ scope).foreach(SessionSql.ident)

  private val t = Fragment.const(table)
  private val u = Fragment.const(users)

  /** 1 件を書く（scopeId は scope の列の値. scope が無ければ無視する）. */
  def insert(actor: Option[UUID],
             via: String,
             action: String,
             target: Option[String],
             detail: Json,
             scopeId: Option[UUID] = None): ConnectionIO[Unit] = {
    val cols = fr0"actor_id, via, action, target, detail" ++
      scope.fold(Fragment.empty)(c => fr0", " ++ Fragment.const0(c))
    val vals = fr0"$actor, $via, $action, $target, $detail" ++ scope.fold(Fragment.empty)(_ => fr0", $scopeId")
    (fr"insert into" ++ t ++ fr0"(" ++ cols ++ fr") values (" ++ vals ++ fr0")").update.run.void
  }

  /** 新しい順に読む. before より前の id・action の前方一致・scopeId（scope の列）で絞る. */
  def listQuery(before: Option[Long],
                action: Option[String],
                limit: Int,
                scopeId: Option[UUID] = None): Query0[AuditLog.Entry] =
    (fr"select a.id, a.at, u.id, u.name, u.avatar_url, a.via, a.action, a.target, a.detail from" ++ t ++
      fr"a left join" ++ u ++ fr"u on u.id = a.actor_id where true" ++
      (scope, scopeId).mapN((c, v) => fr"and" ++ Fragment.const0("a." + c) ++ fr" = $v").getOrElse(Fragment.empty) ++
      before.fold(Fragment.empty)(b => fr"and a.id < $b") ++
      action.fold(Fragment.empty)(x => fr"and a.action like ${Sql.likeEscape(x) + "%"}") ++
      fr"order by a.id desc limit $limit")
      .query[(Long, Instant, Option[UUID], Option[String], Option[String], String, String, Option[String], Json)]
      .map(r => AuditLog.Entry(r._1, r._2, (r._3, r._4).mapN(AuditLog.Actor(_, _, r._5)), r._6, r._7, r._8, r._9))

  def list(before: Option[Long],
           action: Option[String],
           limit: Int,
           scopeId: Option[UUID] = None): ConnectionIO[List[AuditLog.Entry]] =
    listQuery(before, action, limit, scopeId).to[List]

  /** days 日より前の記録を消す（消した件数）. */
  def purge(days: Int): ConnectionIO[Int] =
    (fr"delete from" ++ t ++ fr"where at < now() - make_interval(days => $days)").update.run
}

object AuditLog {

  /** 操作した人（利用者の表に残っていれば）. */
  final case class Actor(id: UUID, name: String, avatarUrl: Option[String])

  /** 監査ログの 1 件. */
  final case class Entry(id: Long,
                         at: Instant,
                         actor: Option[Actor],
                         via: String,
                         action: String,
                         target: Option[String],
                         detail: Json)
}

/**
 * 監査ログのストア（各サービスの ActivityStore）. 画面に返す形（A）への変換だけをサービスで書く.
 * {{{
 * final class ActivityStore(xa: Transactor[IO]) extends AuditLogStore[AuditDto](xa, AuditLog(scope = Some("vault_id"))) {
 *   protected def dto(e: AuditLog.Entry) = AuditDto(e.id, e.at, e.actor.map(a => UserBrief(a.id, a.name, a.avatarUrl)), …)
 * }
 * }}}
 */
abstract class AuditLogStore[A](xa: Transactor[IO], log: AuditLog = AuditLog()) extends TxStore(xa) {

  protected def dto(e: AuditLog.Entry): A

  /** 1 件を書く（scopeId は AuditLog.scope の列の値）. */
  def audit(actor: Option[UUID],
            via: String,
            action: String,
            target: Option[String],
            detail: Json,
            scopeId: Option[UUID] = None): IO[Unit] =
    tx(log.insert(actor, via, action, target, detail, scopeId))

  /** 監査ログ（新しい順）. scopeId を指定すると、その対象の操作だけ. */
  def auditLog(before: Option[Long], action: Option[String], limit: Int, scopeId: Option[UUID] = None): IO[List[A]] =
    tx(log.list(before, action, limit, scopeId)).map(_.map(dto))

  def purgeAudit(days: Int): IO[Int] = tx(log.purge(days))
}

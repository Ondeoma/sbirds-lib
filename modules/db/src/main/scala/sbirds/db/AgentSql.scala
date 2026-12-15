package sbirds.db

import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import sbirds.shared.{AgentAccountDto, AgentAccounts, AgentKeyDto}

import java.time.Instant
import java.util.UUID

/**
 * エージェント専用アカウント（`sbirds.shared.AgentAccounts`）の SQL（`IdpRevokeSql` と同じく、表と列の名前をサービスごとに渡す）.
 * アカウントは利用者の表の行（sub が `agent:<uuid>`）、キーはそのサービスの API キーの表の行（ハッシュだけを保存する）.
 * 名前は Fragment.const でそのまま SQL に埋めるので、コードに書いた定数だけを渡す. トランザクションはサービスの側で掛ける.
 *
 * キーの表の形: `id uuid, user_id uuid, name text, prefix text, <keyHash> bytea, <scope の列>, created_at, expires_at, last_used_at, revoked_at`.
 *
 * @param users    利用者の表
 * @param sub      利用者の表の OIDC の sub
 * @param disabled 利用者の表の、管理者が止めた印（boolean）
 * @param keys     API キーの表
 * @param keyHash  キーの表の、キーのハッシュの列
 * @param readOnly キーの表に書く、参照のみの権限（列の名前と値. 例: `"scopes" -> fr0"array['read']"`）
 * @param extra    利用者の表に作るときに足す列（not null の列など. 値は作る行の id から決める）
 */
final case class AgentSql(users: String = "app_user",
                          sub: String = "sub",
                          disabled: String = "disabled",
                          keys: String = "api_key",
                          keyHash: String = "key_hash",
                          readOnly: (String, Fragment) = "scopes" -> fr0"array['read']",
                          extra: List[(String, UUID => Fragment)] = Nil) {

  (List(users, sub, disabled, keys, keyHash, readOnly._1) ++ extra.map(_._1)).foreach(SessionSql.ident)

  private def c(n: String): Fragment = Fragment.const(n)
  private val u = c(users)
  private val k = c(keys)
  private val isAgent = c(sub) ++ fr"like ${AgentAccounts.LikePattern}"

  /** 作る（作った行の id）. */
  def create(name: String): ConnectionIO[UUID] = {
    val id = UUID.randomUUID()
    val cols = (List("id", sub, "name") ++ extra.map(_._1)).map(c).intercalate(fr",")
    val vals = (List(fr"$id", fr"${AgentAccounts.Prefix + UUID.randomUUID()}", fr"$name") ++ extra.map(_._2(id)))
      .intercalate(fr",")
    (fr"insert into" ++ u ++ fr"(" ++ cols ++ fr") values (" ++ vals ++ fr")").update.run.as(id)
  }

  /** 専用アカウントか（ほかの利用者・無い id は false）. */
  def exists(id: UUID): ConnectionIO[Boolean] =
    (fr"select exists(select 1 from" ++ u ++ fr"where id = $id and" ++ isAgent ++ fr")").query[Boolean].unique

  /** 使える専用アカウントか（止めていない）. */
  def active(id: UUID): ConnectionIO[Boolean] =
    (fr"select exists(select 1 from" ++ u ++ fr"where id = $id and not" ++ c(disabled) ++ fr"and" ++ isAgent ++ fr")")
      .query[Boolean].unique

  /** 一覧（名前の順. 失効していないキーを付ける）. */
  def list: ConnectionIO[List[AgentAccountDto]] =
    for {
      as <-
      (fr"select id, name," ++ c(disabled) ++ fr", created_at from" ++ u ++ fr"where" ++ isAgent ++
        fr"order by lower(name), created_at").query[(UUID, String, Boolean, Instant)].to[List]
      ks <- as.map(_._1).toNel.fold(List.empty[(UUID, AgentKeyDto)].pure[ConnectionIO])(ids =>
        (fr"select user_id, id, name, prefix, created_at, expires_at, last_used_at from" ++ k ++
          fr"where revoked_at is null and" ++ Fragments.in(fr"user_id", ids) ++ fr"order by created_at desc")
          .query[(UUID, AgentKeyDto)].to[List]
      )
    } yield {
      val byUser = ks.groupMap(_._1)(_._2)
      as.map((id, n, d, at) => AgentAccountDto(id, n, d, at, byUser.getOrElse(id, Nil)))
    }

  /** 名前・止めるかを変える（専用アカウントでなければ false）. */
  def update(id: UUID, name: Option[String], off: Option[Boolean]): ConnectionIO[Boolean] = {
    val sets = name.map(n => fr"name = $n").toList ++ off.map(d => c(disabled) ++ fr"= $d").toList
    if sets.isEmpty then exists(id)
    else
      (fr"update" ++ u ++ fr"set" ++ sets.intercalate(fr",") ++ fr"where id = $id and" ++ isAgent).update.run.map(_ > 0)
  }

  /** 参照のみのキーを書く（hash はキーの SHA-256）. 書いたキーを返す. */
  def insertKey(agent: UUID,
                name: String,
                prefix: String,
                hash: Array[Byte],
                expires: Option[Instant]): ConnectionIO[AgentKeyDto] = {
    val id = UUID.randomUUID()
    (fr"insert into" ++ k ++ fr"(id, user_id, name, prefix," ++ c(keyHash) ++ fr"," ++ c(readOnly._1) ++
      fr", expires_at) values ($id, $agent, $name, $prefix, $hash," ++ readOnly._2 ++ fr", $expires)" ++
      fr"returning id, name, prefix, created_at, expires_at, last_used_at").query[AgentKeyDto].unique
  }

  /** キーを失効させる（その専用アカウントの、失効していないキーだけ. 無ければ false）. */
  def revokeKey(agent: UUID, id: UUID): ConnectionIO[Boolean] =
    (fr"update" ++ k ++
      fr"set revoked_at = now() where id = $id and user_id = $agent and revoked_at is null and user_id in (select id from" ++
      u ++ fr"where" ++ isAgent ++ fr")").update.run.map(_ > 0)
}

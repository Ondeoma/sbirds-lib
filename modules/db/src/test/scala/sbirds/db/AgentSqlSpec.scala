package sbirds.db

import cats.effect.*
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import sbirds.shared.AgentAccounts

import java.util.UUID

/** AgentSql: エージェント専用アカウントの SQL. DB を使う確かめは SBIRDS_TEST_DB_URL があるときだけ流す. */
class AgentSqlSpec extends munit.FunSuite {

  private val dbUrl = sys.env.get("SBIRDS_TEST_DB_URL").filter(_.nonEmpty)

  test("表・列の名前に識別子でないものは渡せない") {
    intercept[IllegalArgumentException](AgentSql(users = "app_user; drop table x"))
    intercept[IllegalArgumentException](AgentSql(readOnly = "scope x" -> fr0"'read'"))
    intercept[IllegalArgumentException](AgentSql(extra = List("a-b" -> (_ => fr0"1"))))
  }

  test("名前の確認・経路") {
    assertEquals(AgentAccounts.validName("  skakapo "), Right("skakapo"))
    assert(AgentAccounts.validName(" ").isLeft)
    assert(AgentAccounts.validName("a\nb").isLeft)
    assert(AgentAccounts.validName("x" * 61).isLeft)
    assertEquals(AgentAccounts.via("mcp", "agent:1"), "agent-mcp")
    assertEquals(AgentAccounts.via("mcp", "sub-1"), "mcp")
  }

  private def withXa(body: Transactor[IO] => Unit): Unit = {
    assume(dbUrl.isDefined, "SBIRDS_TEST_DB_URL がないので DB を使う確かめは飛ばします")
    val schema = s"sbl_agent_${UUID.randomUUID().toString.replace("-", "").take(12)}"
    val user = sys.env.getOrElse("SBIRDS_TEST_DB_USER", "")
    val password = sys.env.getOrElse("SBIRDS_TEST_DB_PASSWORD", "")
    val base = Transactor.fromDriverManager[IO]("org.postgresql.Driver", dbUrl.get, user, password, None)
    sql"create schema if not exists ${Fragment.const(schema)}".update.run.transact(base).unsafeRunSync()
    val sep = if dbUrl.get.contains("?") then "&" else "?"
    val xa = Transactor.fromDriverManager[IO](
      "org.postgresql.Driver",
      s"${dbUrl.get}${sep}currentSchema=$schema",
      user,
      password,
      None
    )
    try {
      (sql"""create table app_user (id uuid primary key, sub text not null unique, name text not null, login text not null unique,
               disabled boolean not null default false, created_at timestamptz not null default now())""".update.run *>
        sql"""create table api_token (id uuid primary key, user_id uuid not null references app_user(id), name text not null,
               prefix text not null, token_hash bytea not null unique, scope text not null, created_at timestamptz not null default now(),
               expires_at timestamptz, last_used_at timestamptz, revoked_at timestamptz)""".update.run)
        .transact(xa).unsafeRunSync()
      body(xa)
    } finally sql"drop schema if exists ${Fragment.const(schema)} cascade".update.run.transact(base).unsafeRunSync()
  }

  test("作る・一覧・名前と止める・参照のみのキーの発行と失効（ほかの利用者には効かない）") {
    withXa { xa =>
      val q = AgentSql(
        keys = "api_token",
        keyHash = "token_hash",
        readOnly = "scope" -> fr0"'read'",
        extra = List("login" -> (id => fr0"${"agent-" + id.toString.take(8)}"))
      )
      val human = UUID.randomUUID()
      val run = (for {
        _ <- sql"insert into app_user (id, sub, name, login) values ($human, 'oidc-1', '人', 'hito')".update.run
        id <- q.create("skakapo")
        sub <- sql"select sub from app_user where id = $id".query[String].unique
        k <- q.insertKey(id, "k1", "skotare_abc", Array[Byte](1, 2, 3), None)
        scope <- sql"select scope from api_token where id = ${k.id}".query[String].unique
        listed <- q.list
        humanIsAgent <- q.exists(human)
        renamed <- q.update(id, Some("skakapo2"), Some(true))
        humanRenamed <- q.update(human, Some("x"), None)
        active <- q.active(id)
        revokedOther <- q.revokeKey(human, k.id)
        revoked <- q.revokeKey(id, k.id)
        again <- q.revokeKey(id, k.id)
        after <- q.list
      } yield (sub, scope, listed, humanIsAgent, renamed, humanRenamed, active, revokedOther, revoked, again, after))
        .transact(xa).unsafeRunSync()
      val (sub, scope, listed, humanIsAgent, renamed, humanRenamed, active, revokedOther, revoked, again, after) = run
      assert(AgentAccounts.isAgent(sub))
      assertEquals(scope, "read")
      assertEquals(listed.map(a => (a.name, a.keys.map(_.name))), List(("skakapo", List("k1"))))
      assert(!humanIsAgent)
      assert(renamed)
      assert(!humanRenamed)
      assert(!active)
      assert(!revokedOther)
      assert(revoked)
      assert(!again)
      assertEquals(after.map(a => (a.name, a.disabled, a.keys)), List(("skakapo2", true, Nil)))
    }
  }
}

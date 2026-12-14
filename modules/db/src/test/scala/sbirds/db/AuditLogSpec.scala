package sbirds.db

import cats.effect.*
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import io.circe.Json

import java.util.UUID

/** AuditLog: 監査ログの SQL. DB を使う確かめは SBIRDS_TEST_DB_URL があるときだけ流す. */
class AuditLogSpec extends munit.FunSuite {

  private val dbUrl = sys.env.get("SBIRDS_TEST_DB_URL").filter(_.nonEmpty)

  private def oneLine(s: String): String = s.replaceAll("\\s+", " ").trim

  test("表・列の名前に識別子でないものは渡せない") {
    intercept[IllegalArgumentException](AuditLog(table = "audit_log; drop table x"))
    intercept[IllegalArgumentException](AuditLog(scope = Some("a b")))
  }

  test("SQL: scope の列は、scope と値の両方があるときだけ絞る") {
    val id = UUID.randomUUID()
    val q = AuditLog(scope = Some("vault_id")).listQuery(Some(10L), Some("x"), 5, Some(id)).sql
    assert(
      oneLine(q).contains("from audit_log a left join app_user u on u.id = a.actor_id where true and a.vault_id = ?"),
      q
    )
    assert(!AuditLog().listQuery(None, None, 5, Some(id)).sql.contains("vault_id"))
  }

  private final class Store(xa: Transactor[IO], log: AuditLog)
    extends AuditLogStore[(String, Option[String])](xa, log) {
    protected def dto(e: AuditLog.Entry) = (e.action, e.actor.map(_.name))
  }

  private def withXa(body: Transactor[IO] => Unit): Unit = {
    assume(dbUrl.isDefined, "SBIRDS_TEST_DB_URL がないので DB を使う確かめは飛ばします")
    val schema = s"sbl_aud_${UUID.randomUUID().toString.replace("-", "").take(12)}"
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
      (sql"create table app_user (id uuid primary key, name text not null, avatar_url text)".update.run *>
        sql"""create table audit_log (id bigserial primary key, at timestamptz not null default now(), actor_id uuid,
               via text not null, action text not null, target text, detail jsonb not null, vault_id uuid)""".update.run)
        .transact(xa).unsafeRunSync()
      body(xa)
    } finally sql"drop schema if exists ${Fragment.const(schema)} cascade".update.run.transact(base).unsafeRunSync()
  }

  test("書く・新しい順に読む・絞る・古いものを消す") {
    withXa { xa =>
      val s = new Store(xa, AuditLog(scope = Some("vault_id")))
      val a = UUID.randomUUID()
      val v = UUID.randomUUID()
      val run = (for {
        _ <- sql"insert into app_user (id, name) values ($a, 'A')".update.run.transact(xa)
        _ <- s.audit(Some(a), "web", "vault.create", Some("x"), Json.obj(), Some(v))
        _ <- s.audit(None, "mcp", "secret.read", None, Json.obj("v" -> Json.fromInt(1)))
        _ <- s.audit(Some(UUID.randomUUID()), "web", "vault.update", None, Json.obj(), Some(v))
        all <- s.auditLog(None, None, 10)
        inV <- s.auditLog(None, None, 10, Some(v))
        vaults <- s.auditLog(None, Some("vault."), 10)
        _ <-
          sql"update audit_log set at = now() - interval '40 days' where action = 'secret.read'".update.run.transact(xa)
        n <- s.purgeAudit(30)
      } yield (all, inV.size, vaults.size, n)).unsafeRunSync()
      assertEquals(run._1, List(("vault.update", None), ("secret.read", None), ("vault.create", Some("A"))))
      assertEquals(run.tail, (2, 2, 1))
    }
  }
}

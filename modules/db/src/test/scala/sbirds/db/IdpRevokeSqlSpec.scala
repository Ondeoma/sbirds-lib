package sbirds.db

import cats.effect.*
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*

import java.util.UUID

/** IdpRevokeSql: IdP で止める・戻す SQL. DB を使う確かめは SBIRDS_TEST_DB_URL（MigrateSpec と同じ）があるときだけ流す. */
class IdpRevokeSqlSpec extends munit.FunSuite {

  private val dbUrl = sys.env.get("SBIRDS_TEST_DB_URL").filter(_.nonEmpty)

  test("表・列の名前に識別子でないものは渡せない") {
    intercept[IllegalArgumentException](IdpRevokeSql(users = "app_user; drop table x"))
    intercept[IllegalArgumentException](IdpRevokeSql(touch = Some("updated_at = null")))
    IdpRevokeSql(users = "users", sessions = "sessions", touch = Some("updated_at"), skip = Some("service"))
  }

  private def withXa(body: Transactor[IO] => Unit): Unit = {
    assume(dbUrl.isDefined, "SBIRDS_TEST_DB_URL がないので DB を使う確かめは飛ばします")
    val schema = s"sbl_idp_${UUID.randomUUID().toString.replace("-", "").take(12)}"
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
      (sql"""create table app_user (id uuid primary key, sub text not null unique, disabled boolean not null default false,
               service boolean not null default false, updated_at timestamptz,
               idp_revoked_at timestamptz, idp_revoked_reason text)""".update.run *>
        sql"create table session (token text primary key, user_id uuid not null references app_user(id))".update.run)
        .transact(xa).unsafeRunSync()
      body(xa)
    } finally sql"drop schema if exists ${Fragment.const(schema)} cascade".update.run.transact(base).unsafeRunSync()
  }

  private def addUser(xa: Transactor[IO], sub: String, disabled: Boolean = false, service: Boolean = false): UUID = {
    val id = UUID.randomUUID()
    (sql"insert into app_user (id, sub, disabled, service) values ($id, $sub, $disabled, $service)".update.run *>
      sql"insert into session (token, user_id) values (${UUID.randomUUID().toString}, $id)".update.run)
      .transact(xa).unsafeRunSync()
    id
  }

  private def mark(xa: Transactor[IO], id: UUID): (Option[java.time.Instant], Option[String], Int, Boolean) =
    (for {
      m <- sql"select idp_revoked_at, idp_revoked_reason, disabled from app_user where id = $id"
        .query[(Option[java.time.Instant], Option[String], Boolean)].unique
      n <- sql"select count(*)::int from session where user_id = $id".query[Int].unique
    } yield (m._1, m._2, n, m._3)).transact(xa).unsafeRunSync()

  test("revoke: 印を付けてセッションを消す. 2 度目は時刻を変えず newly = false. 知らない sub は None") {
    withXa { xa =>
      val sql = IdpRevokeSql()
      val a = addUser(xa, "s-a")
      val r1 = sql.revoke("s-a", "disabled").transact(xa).unsafeRunSync()
      val (at1, why1, n1, _) = mark(xa, a)
      val r2 = sql.revoke("s-a", "deleted").transact(xa).unsafeRunSync()
      val (at2, why2, _, _) = mark(xa, a)
      assertEquals(r1, Some(IdpRevokeSql.Revoked(a, newly = true)))
      assertEquals(r2, Some(IdpRevokeSql.Revoked(a, newly = false)))
      assert(at1.isDefined)
      assertEquals(at2, at1)
      assertEquals((why1, why2, n1), (Some("disabled"), Some("deleted"), 0))
      assertEquals(sql.revoke("nobody", "disabled").transact(xa).unsafeRunSync(), None)
    }
  }

  test("restore: IdP の印だけを外す（管理者の disabled は残す）. 印が無ければ None") {
    withXa { xa =>
      val sql = IdpRevokeSql()
      val a = addUser(xa, "s-a", disabled = true)
      sql.revoke("s-a", "disabled").transact(xa).unsafeRunSync()
      assertEquals(sql.restore("s-a").transact(xa).unsafeRunSync(), Some(a))
      assertEquals(sql.restore("s-a").transact(xa).unsafeRunSync(), None)
      val (at, why, _, disabled) = mark(xa, a)
      assertEquals((at, why, disabled), (None, None, true))
    }
  }

  test("touch は止める・戻すときに now() を入れ、skip の人は止めない・一覧に入れない") {
    withXa { xa =>
      val sql = IdpRevokeSql(touch = Some("updated_at"), skip = Some("service"))
      addUser(xa, "s-a")
      val svc = addUser(xa, "s-svc", service = true)
      sql.revoke("s-a", "disabled").transact(xa).unsafeRunSync()
      val touched = sql"select updated_at is not null from app_user where sub = 's-a'".query[Boolean].unique
        .transact(xa).unsafeRunSync()
      assert(touched)
      assertEquals(sql.revoke("s-svc", "disabled").transact(xa).unsafeRunSync(), None)
      assertEquals(mark(xa, svc)._3, 1)
      assertEquals(sql.subs().transact(xa).unsafeRunSync(), List("s-a"))
    }
  }

  test("subs: 止めた人も含め、頭で除く sub・where の条件で除く人を外して、sub の順に返す") {
    withXa { xa =>
      val sql = IdpRevokeSql()
      List("s-b", "dev:x", "bot:1", "s-a", "s-c").foreach(addUser(xa, _))
      sql.revoke("s-c", "disabled").transact(xa).unsafeRunSync()
      assertEquals(sql.subs().transact(xa).unsafeRunSync(), List("bot:1", "s-a", "s-b", "s-c"))
      assertEquals(
        sql.subs(List("dev:", "bot:"), Some(fr"sub <> 's-b'")).transact(xa).unsafeRunSync(),
        List("s-a", "s-c")
      )
    }
  }
}

package sbirds.db

import cats.effect.*
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*

import java.time.Instant
import java.util.UUID

/** SessionSql: セッションとログインの途中の状態の SQL. DB を使う確かめは SBIRDS_TEST_DB_URL があるときだけ流す. */
class SessionSqlSpec extends munit.FunSuite {

  private val dbUrl = sys.env.get("SBIRDS_TEST_DB_URL").filter(_.nonEmpty)
  private val h = Array[Byte](1, 2, 3)
  private val now = Instant.parse("2026-01-01T00:00:00Z")

  private def oneLine(s: String): String = s.replaceAll("\\s+", " ").trim

  test("表・列の名前に識別子でないものは渡せない") {
    intercept[IllegalArgumentException](SessionSql(sessions = "session; drop table x"))
    intercept[IllegalArgumentException](SessionSql(oldClaims = Some("a b")))
    intercept[IllegalArgumentException](SessionSql(stateMinutes = 0))
    intercept[IllegalArgumentException](SessionSql().create(h, UUID.randomUUID(), now, None, List("x y" -> fr0"1")))
  }

  test("SQL: 読み取りは coalesce(sso_claims, id_token). 前の列が無ければ sso_claims だけ") {
    assertEquals(
      oneLine(SessionSql().claimsQuery(h).sql),
      "select coalesce(sso_claims, id_token) from session where token_hash = ?"
    )
    assertEquals(
      oneLine(SessionSql(oldClaims = None).claimsQuery(h).sql),
      "select sso_claims from session where token_hash = ?"
    )
  }

  private def withXa(body: Transactor[IO] => Unit): Unit = {
    assume(dbUrl.isDefined, "SBIRDS_TEST_DB_URL がないので DB を使う確かめは飛ばします")
    val schema = s"sbl_ses_${UUID.randomUUID().toString.replace("-", "").take(12)}"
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
      (sql"""create table app_user (id uuid primary key, name text not null, disabled boolean not null default false)""".update.run *>
        sql"""create table session (token_hash bytea primary key, user_id uuid not null references app_user(id),
               expires_at timestamptz not null, sso_claims text, id_token text, ip text,
               created_at timestamptz not null default now())""".update.run *>
        sql"""create table login_state (state text primary key, verifier text not null, nonce text not null,
               return_to text not null, created_at timestamptz not null default now())""".update.run)
        .transact(xa).unsafeRunSync()
      body(xa)
    } finally sql"drop schema if exists ${Fragment.const(schema)} cascade".update.run.transact(base).unsafeRunSync()
  }

  test("作る・持ち主を読む・項目を読む・消す・期限切れを消す") {
    withXa { xa =>
      val s = SessionSql()
      val a = UUID.randomUUID()
      val b = UUID.randomUUID()
      val later = Instant.now().plusSeconds(3600)
      val run = (for {
        _ <- sql"insert into app_user (id, name) values ($a, 'A'), ($b, 'B')".update.run
        _ <- sql"update app_user set disabled = true where id = $b".update.run
        _ <- s.create(Array[Byte](1), a, later, Some("{}"), List("ip" -> fr0"${"192.0.2.1"}"))
        _ <- s.create(Array[Byte](2), b, later, None)
        _ <- s.create(Array[Byte](3), a, Instant.now().minusSeconds(10), None)
        _ <- sql"update session set id_token = 'old' where token_hash = ${Array[Byte](2)}".update.run
        ip <- sql"select ip from session where token_hash = ${Array[Byte](1)}".query[Option[String]].unique
        id1 <- s.userId(Array[Byte](1), Instant.now())
        id3 <- s.userId(Array[Byte](3), Instant.now())
        o1 <-
          s.owner[(String, Option[String])](Array[Byte](1), Instant.now(), fr"u.name, s.ip", Some(fr"not u.disabled"))
        o2 <- s.owner[String](Array[Byte](2), Instant.now(), fr"u.name", Some(fr"not u.disabled"))
        o2a <- s.owner[String](Array[Byte](2), Instant.now(), fr"app_user.name", None, alias = "app_user")
        c1 <- s.claimsOf(Array[Byte](1))
        c2 <- s.claimsOf(Array[Byte](2))
        _ <- s.purge(Instant.now())
        left <- sql"select count(*)::int from session".query[Int].unique
        d <- s.delete(Array[Byte](1))
        du <- s.deleteUser(b)
      } yield (ip, id1, id3, o1, o2, o2a, c1, c2, left, d, du)).transact(xa).unsafeRunSync()
      assertEquals(
        run,
        (
          Some("192.0.2.1"),
          Some(a),
          None,
          Some(("A", Some("192.0.2.1"))),
          None,
          Some("B"),
          Some("{}"),
          Some("old"),
          2,
          1,
          1
        )
      )
    }
  }

  test("ログインの途中の状態: 1 回だけ取り出せる. 期限を過ぎたものは取れず、purge で消える") {
    withXa { xa =>
      val s = SessionSql(stateMinutes = 10)
      val run = (for {
        _ <- s.saveState("st", "v", "n", "/r")
        _ <- s.saveState("old", "v", "n", "/r")
        _ <- s.saveState("older", "v", "n", "/r")
        _ <- sql"update login_state set created_at = now() - interval '11 minutes' where state = 'old'".update.run
        _ <- sql"update login_state set created_at = now() - interval '2 hours' where state = 'older'".update.run
        t1 <- s.takeState("st")
        t2 <- s.takeState("st")
        t3 <- s.takeState("old")
        _ <- s.purge(Instant.now())
        left <- sql"select state from login_state".query[String].to[List]
      } yield (t1, t2, t3, left)).transact(xa).unsafeRunSync()
      assertEquals(run, (Some(("v", "n", "/r")), None, None, List("old")))
    }
  }
}

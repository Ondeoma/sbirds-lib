package sbirds.db

import cats.effect.*
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*

import scala.concurrent.duration.*

/**
 * SharedCounter: 全ノードで共有する回数. DB を使うので SBIRDS_TEST_DB_URL（MigrateSpec と同じ）があるときだけ流す.
 * 使い捨てのスキーマを作って流し、最後に消す.
 */
class SharedCounterSpec extends munit.FunSuite {

  private val dbUrl = sys.env.get("SBIRDS_TEST_DB_URL").filter(_.nonEmpty)

  private def withCounter(body: (SharedCounter, Transactor[IO]) => Unit): Unit = {
    assume(dbUrl.isDefined, "SBIRDS_TEST_DB_URL がないので DB を使う確かめは飛ばします")
    val schema = s"sbl_counter_${java.util.UUID.randomUUID().toString.replace("-", "").take(12)}"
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
      sql"create table rate_counter (key text primary key, window_end timestamptz not null, n int not null)".update.run
        .transact(xa).unsafeRunSync()
      body(new SharedCounter(xa), xa)
    } finally sql"drop schema if exists ${Fragment.const(schema)} cascade".update.run.transact(base).unsafeRunSync()
  }

  test("窓の間は数え続け、別の鍵とは混ざらない. reset で数え直す") {
    withCounter { (c, _) =>
      val io = for {
        a <- List.fill(3)(c.hit("pw:1", 1.minute)).sequence
        b <- c.hit("pw:2", 1.minute)
        n <- c.count("pw:1")
        _ <- c.reset("pw:1")
        z <- c.count("pw:1")
      } yield (a, b, n, z)
      assertEquals(io.unsafeRunSync(), (List(1, 2, 3), 1, 3, 0))
    }
  }

  test("窓が過ぎたら 1 から数え直し、purge で消える") {
    withCounter { (c, xa) =>
      val io = for {
        _ <- c.hit("k", 1.minute)
        _ <- c.hit("k", 1.minute)
        // 窓が過ぎたことにする
        _ <- sql"update rate_counter set window_end = now() - interval '1 second'".update.run.transact(xa)
        z <- c.count("k")
        n <- c.hit("k", 1.minute)
        _ <- c.hit("old", 1.minute)
        _ <-
          sql"update rate_counter set window_end = now() - interval '1 second' where key = 'old'".update.run.transact(
            xa
          )
        p <- c.purge
      } yield (z, n, p)
      assertEquals(io.unsafeRunSync(), (0, 1, 1))
    }
  }
}

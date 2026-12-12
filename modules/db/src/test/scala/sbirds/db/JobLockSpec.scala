package sbirds.db

import cats.effect.*
import cats.effect.unsafe.implicits.global
import doobie.*
import doobie.implicits.*

import scala.concurrent.duration.*

/** JobLock: 複数ノードで 1 つだけ動かすリース. DB を使うので SBIRDS_TEST_DB_URL（MigrateSpec と同じ）があるときだけ流す. */
class JobLockSpec extends munit.FunSuite {

  private val dbUrl = sys.env.get("SBIRDS_TEST_DB_URL").filter(_.nonEmpty)

  private def withXa(body: Transactor[IO] => Unit): Unit = {
    assume(dbUrl.isDefined, "SBIRDS_TEST_DB_URL がないので DB を使う確かめは飛ばします")
    val schema = s"sbl_lock_${java.util.UUID.randomUUID().toString.replace("-", "").take(12)}"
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
      sql"create table job_lock (name text primary key, holder text not null, expires_at timestamptz not null)".update
        .run.transact(xa).unsafeRunSync()
      body(xa)
    } finally sql"drop schema if exists ${Fragment.const(schema)} cascade".update.run.transact(base).unsafeRunSync()
  }

  test("once: 期限の間は、取ったノードも、ほかのノードも動かさない. 切れたら 1 つだけが動かす") {
    withXa { xa =>
      val a = new JobLock(xa, "node-a")
      val b = new JobLock(xa, "node-b")
      var ran = List.empty[String]
      def job(n: String) = IO { ran = n :: ran }
      a.once("daily", 1.hour)(job("a")).unsafeRunSync()
      a.once("daily", 1.hour)(job("a")).unsafeRunSync()
      b.once("daily", 1.hour)(job("b")).unsafeRunSync()
      assertEquals(ran, List("a"))
      sql"update job_lock set expires_at = now() - interval '1 second'".update.run.transact(xa).unsafeRunSync()
      b.once("daily", 1.hour)(job("b")).unsafeRunSync()
      a.once("daily", 1.hour)(job("a")).unsafeRunSync()
      assertEquals(ran, List("b", "a"))
      // acquire（前からの動き）は、取ったノードなら延長する
      assert(b.acquire("daily", 1.hour).unsafeRunSync())
      assert(!a.acquire("daily", 1.hour).unsafeRunSync())
    }
  }
}

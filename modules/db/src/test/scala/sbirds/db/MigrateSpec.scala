package sbirds.db

import cats.effect.unsafe.implicits.global
import org.flywaydb.core.api.FlywayException
import sbirds.shared.{AppError, LibErrorCode}

import java.sql.{DriverManager, SQLException}

/**
 * マイグレーション（Database.migrate）の確かめ.
 * DB を使うものは SBIRDS_TEST_DB_URL（と SBIRDS_TEST_DB_USER・SBIRDS_TEST_DB_PASSWORD）があるときだけ流す.
 * 開発用の DB（例: 各サービスの docker-compose.dev.yml の db）に、使い捨てのスキーマを作って流し、最後に消す.
 */
class MigrateSpec extends munit.FunSuite {

  private def flywayError(state: String): FlywayException =
    new FlywayException("Migration V8__x.sql failed", new SQLException("ERROR: column already exists", state))

  test("列・表がすでにある失敗は MigrationConflict にして、再試行しない") {
    Database.classify(flywayError("42701")) match {
      case a: AppError =>
        assertEquals(a.code, LibErrorCode.MigrationConflict)
        assert(!Database.retryable(a))
      case other => fail(s"AppError になっていません: $other")
    }
  }

  test("接続が切れた・読み取り専用などの失敗は、そのまま再試行する") {
    List("08006", "25006", "57P01").foreach { st =>
      val e = Database.classify(flywayError(st))
      assert(!e.isInstanceOf[AppError], st)
      assert(Database.retryable(e), st)
    }
    assert(Database.retryable(AppError(LibErrorCode.MigrateNotPrimary, "x")))
    assert(Database.retryable(AppError(LibErrorCode.MigrationLost, "x")))
  }

  test("例外の連なりから SQLSTATE を拾う") {
    assertEquals(Database.sqlState(new RuntimeException(flywayError("42P07"))), Some("42P07"))
    assertEquals(Database.sqlState(new RuntimeException("x")), None)
  }

  private val dbUrl = sys.env.get("SBIRDS_TEST_DB_URL").filter(_.nonEmpty)

  private def withSchema(body: (DbConfig, String) => Unit): Unit = {
    assume(dbUrl.isDefined, "SBIRDS_TEST_DB_URL がないので DB を使う確かめは飛ばします")
    val cfg = DbConfig(
      dbUrl.get,
      sys.env.getOrElse("SBIRDS_TEST_DB_USER", ""),
      sys.env.getOrElse("SBIRDS_TEST_DB_PASSWORD", "")
    )
    val schema = s"sbl_migrate_${java.util.UUID.randomUUID().toString.replace("-", "").take(12)}"
    try body(cfg, schema)
    finally exec(cfg, s"drop schema if exists $schema cascade")
  }

  private def exec(cfg: DbConfig, sqlText: String): Unit = {
    val c = DriverManager.getConnection(cfg.url, cfg.user, cfg.password)
    try { c.createStatement().execute(sqlText); () }
    finally c.close()
  }

  private def query(cfg: DbConfig, sqlText: String): String = {
    val c = DriverManager.getConnection(cfg.url, cfg.user, cfg.password)
    try {
      val rs = c.createStatement().executeQuery(sqlText)
      rs.next()
      rs.getString(1)
    } finally c.close()
  }

  test("移行の SQL と履歴の行は、同じトランザクションでコミットされる") {
    withSchema { (cfg, schema) =>
      val conf = Database.flyway(cfg).schemas(schema).createSchemas(true).locations("classpath:sbirds/db/migrate/ok")
      assertEquals(Database.migrate(conf).unsafeRunSync(), 2)
      // 同じトランザクションで書いた行は xmin（書いたトランザクションの ID）が同じになる
      val same = query(
        cfg,
        s"""select (m.xmin::text = h.xmin::text)::text
            from $schema.marker m, $schema.flyway_schema_history h where h.version = '1'"""
      )
      assertEquals(same, "true")
      // 2 回目は何も適用しない
      assertEquals(Database.migrate(conf).unsafeRunSync(), 0)
    }
  }

  test("列がすでにあるときは MigrationConflict で止まり、履歴の行は足されない") {
    withSchema { (cfg, schema) =>
      exec(cfg, s"create schema $schema; create table $schema.pre (c int)")
      val conf = Database.flyway(cfg).schemas(schema).baselineOnMigrate(true).baselineVersion("0")
        .locations("classpath:sbirds/db/migrate/conflict")
      val e = Database.migrate(conf).attempt.unsafeRunSync()
      e match {
        case Left(a: AppError) => assertEquals(a.code, LibErrorCode.MigrationConflict)
        case other => fail(s"MigrationConflict になっていません: $other")
      }
      assertEquals(query(cfg, s"select count(*)::text from $schema.flyway_schema_history where version = '1'"), "0")
    }
  }
}

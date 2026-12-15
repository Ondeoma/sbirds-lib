package sbirds.testkit

import cats.effect.*
import cats.syntax.all.*
import doobie.Transactor
import munit.CatsEffectSuite
import sbirds.db.{Database, DbConfig}

/**
 * DB を使うテストの土台. TEST_DATABASE_URL がなければ、DB を使うテスト（withDb）は飛ばす
 * （例: jdbc:postgresql://localhost:54360/sruru_test. 利用者・パスワードは TEST_DATABASE_USER・TEST_DATABASE_PASSWORD.
 * 無ければ service）. マイグレーションを流した DB をスイートで 1 つ使う.
 * {{{
 * class StoreSpec extends sbirds.testkit.DbSuite("stoutouwai") {
 *   withDb("…") { xa => … }
 * }
 * }}}
 *
 * @param service 利用者・パスワードの既定（サービスの名前）
 */
abstract class DbSuite(service: String) extends CatsEffectSuite {

  protected val dbCfg: Option[DbConfig] = DbSuite.config(service)

  /** SQL ごとのトレース・メトリクスを残すか（Database.transactor の telemetry）. */
  protected def telemetry: Boolean = true

  /** テスト用の DB をマイグレーションする（作り直すときなどは上書きする. 既定は Database.migrate）. */
  protected def migrate(c: DbConfig): IO[Int] = Database.migrate(c)

  /**
   * マイグレーションを流した DB のトランザクター（DB が無ければ失敗する）.
   * トランザクターから作るもの（ストア・Routes など）をまとめてスイートの fixture にするときに使う:
   * {{{
   * private val env = ResourceSuiteLocalFixture("env", xaResource.map(xa => Env(new Store(xa))))
   * override def munitFixtures = if dbCfg.isDefined then List(env) else Nil
   * }}}
   */
  protected def xaResource: Resource[IO, Transactor[IO]] =
    dbCfg.fold(Resource.eval(IO.raiseError[Transactor[IO]](new RuntimeException("TEST_DATABASE_URL が未設定"))))(c =>
      Resource.eval(migrate(c)) *> Database.transactor(c, telemetry)
    )

  /** マイグレーションを流した DB（スイートで 1 つ）. */
  protected val xaFixture: munit.catseffect.IOFixture[Transactor[IO]] = ResourceSuiteLocalFixture("xa", xaResource)

  /**
   * DB があるときにスイートで始める fixture（既定は xaFixture）. xaResource から自分の環境を組むときは、それに替える:
   * {{{
   * private val env = ResourceSuiteLocalFixture("env", xaResource.flatMap(xa => …Resource[IO, Env]…))
   * override protected def dbFixtures = List(env)
   * withDbFixture("…", env) { e => … }
   * }}}
   */
  protected def dbFixtures: List[munit.AnyFixture[?]] = List(xaFixture)

  override def munitFixtures = if dbCfg.isDefined then dbFixtures else Nil

  /** DB を使うテスト（DB がなければ飛ばす）. */
  protected def withDb(name: String)(body: Transactor[IO] => IO[Unit]): Unit = withDbFixture(name, xaFixture)(body)

  /** fixture（dbFixtures に入れたもの）の値を使うテスト（DB がなければ飛ばす）. */
  protected def withDbFixture[A](name: String, fixture: munit.catseffect.IOFixture[A])(body: A => IO[Unit]): Unit =
    test(name)(if dbCfg.isEmpty then IO(assume(false, "TEST_DATABASE_URL が未設定")) else body(fixture()))
}

object DbSuite {

  /** TEST_DATABASE_URL・TEST_DATABASE_USER・TEST_DATABASE_PASSWORD から（URL が無ければ None. 利用者・パスワードの既定は name）. */
  def config(name: String): Option[DbConfig] =
    sys.env.get("TEST_DATABASE_URL").filter(_.nonEmpty).map(url =>
      DbConfig(url, sys.env.getOrElse("TEST_DATABASE_USER", name), sys.env.getOrElse("TEST_DATABASE_PASSWORD", name))
    )

  /**
   * マイグレーションを流す. 適用済みの内容と食い違ったとき（まだ本番に出していないマイグレーションを書き換えたときなど）は、
   * テスト用の DB（名前が _test で終わるもの）に限って中身を消して作り直す（ほかの DB ならそのまま失敗する）.
   * {{{
   * override protected def migrate(c: DbConfig) = sbirds.testkit.DbSuite.migrateRecreating(c)
   * }}}
   */
  def migrateRecreating(c: DbConfig): IO[Int] =
    Database.migrate(c).handleErrorWith {
      case _: org.flywaydb.core.api.exception.FlywayValidateException if isTestDb(c.url) =>
        IO.blocking(
          org.flywaydb.core.Flyway.configure().dataSource(c.url, c.user, c.password).cleanDisabled(false).load().clean()
        ) *> Database.migrate(c)
      case e => IO.raiseError(e)
    }

  /** テスト用の DB の URL か（DB の名前が _test で終わる）. */
  private[testkit] def isTestDb(url: String): Boolean = url.matches(".*/[\\w-]+_test(\\?.*)?$")
}

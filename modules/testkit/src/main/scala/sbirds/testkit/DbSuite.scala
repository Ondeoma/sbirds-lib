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

  /** マイグレーションを流した DB（スイートで 1 つ）. */
  protected val xaFixture: munit.catseffect.IOFixture[Transactor[IO]] = ResourceSuiteLocalFixture(
    "xa",
    dbCfg.fold(Resource.eval(IO.raiseError[Transactor[IO]](new RuntimeException("TEST_DATABASE_URL が未設定"))))(c =>
      Resource.eval(migrate(c)) *> Database.transactor(c, telemetry)
    )
  )

  override def munitFixtures = if dbCfg.isDefined then List(xaFixture) else Nil

  /** DB を使うテスト（DB がなければ飛ばす）. */
  protected def withDb(name: String)(body: Transactor[IO] => IO[Unit]): Unit =
    test(name)(if dbCfg.isEmpty then IO(assume(false, "TEST_DATABASE_URL が未設定")) else body(xaFixture()))
}

object DbSuite {

  /** TEST_DATABASE_URL・TEST_DATABASE_USER・TEST_DATABASE_PASSWORD から（URL が無ければ None. 利用者・パスワードの既定は name）. */
  def config(name: String): Option[DbConfig] =
    sys.env.get("TEST_DATABASE_URL").filter(_.nonEmpty).map(url =>
      DbConfig(url, sys.env.getOrElse("TEST_DATABASE_USER", name), sys.env.getOrElse("TEST_DATABASE_PASSWORD", name))
    )
}

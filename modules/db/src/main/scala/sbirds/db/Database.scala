package sbirds.db

import cats.effect.*
import com.zaxxer.hikari.HikariConfig
import doobie.*
import doobie.hikari.HikariTransactor
import doobie.implicits.*
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
import org.flywaydb.core.api.configuration.FluentConfiguration
import sbirds.shared.{AppError, ErrorCode, LibErrorCode}

import java.sql.SQLException
import javax.sql.DataSource
import scala.concurrent.duration.*

final case class DbConfig(url: String, user: String, password: String, maxPoolSize: Int = 10)

/** DB への接続（HikariCP のプール）と、マイグレーション（Flyway. 各サービスの db/migration を適用する）。 */
object Database {

  /**
   * Flyway の設定.
   *
   * PostgreSQL の Flyway は既定（postgresql.transactional.lock = true）だと、移行の SQL を「移行用の接続」の
   * トランザクションで流してコミットし、そのあと flyway_schema_history の行を「別の接続」のトランザクション
   * （ロックの pg_advisory_xact_lock と同じもの）で足してコミットする. 2 つのコミットの間で DB が切り替わったり
   * 接続が切れたりすると（非同期の複製では WAL の後ろだけが失われる）、「列はできたのに履歴の行が無い」状態が残る.
   * transactional.lock = false にすると、Flyway は 1 本の接続だけを使い（ロックはセッションの advisory lock）、
   * 移行の SQL と履歴の行を同じトランザクションでコミットする. どちらか片方だけが残ることはなくなる.
   */
  def flyway(cfg: DbConfig): FluentConfiguration =
    Flyway.configure()
      .dataSource(cfg.url, cfg.user, cfg.password)
      .configuration(java.util.Map.of("flyway.postgresql.transactional.lock", "false"))

  /**
   * マイグレーションする（適用した数を返す）. 前後で接続先がプライマリかを確かめ、適用のあとに未適用のものが
   * 残っていれば（切り替わりでコミットが失われた）MigrationLost で止める. 再試行は migrateWithRetry で.
   */
  def migrate(cfg: DbConfig): IO[Int] = migrate(flyway(cfg))

  def migrate(conf: FluentConfiguration): IO[Int] =
    IO.blocking {
      ensurePrimary(conf.getDataSource, "前")
      val fw = conf.load()
      val n =
        try fw.migrate().migrationsExecuted
        catch { case e: FlywayException => throw classify(e) }
      ensurePrimary(conf.getDataSource, "後")
      val pending = fw.info().pending()
      if pending.nonEmpty then
        throw AppError(
          LibErrorCode.MigrationLost,
          s"適用のあとも未適用のマイグレーションがあります: ${pending.map(_.getScript).mkString(", ")}"
        )
      n
    }

  /**
   * DB（プライマリ）が使えるまで待ってからマイグレーションする. 複数ノードが同時に起動しても Flyway のロックで 1 回だけ適用される.
   * つながらない・プライマリでない・切り替わりで失われた、は notReady のコードでログに出して再試行する.
   * DB の状態と合わない（MigrationConflict）・Flyway の検証の失敗（チェックサムの違いなど）は、何度やっても同じなので
   * 再試行せずにすぐ止める.
   */
  def migrateWithRetry(cfg: DbConfig,
                       attempts: Int = 60,
                       every: FiniteDuration = 2.seconds,
                       notReady: ErrorCode = LibErrorCode.DatabaseNotReady): IO[Int] = {
    def go(attempt: Int): IO[Int] =
      migrate(cfg).handleErrorWith { e =>
        if !retryable(e) then sbirds.observe.Log.report(codeOf(e), redact(e.getMessage), e) *> IO.raiseError(e)
        else if attempt >= attempts then IO.raiseError(e)
        else
          sbirds.observe.Log.report(notReady, s"${redact(e.getMessage).take(200)}; retry $attempt/$attempts") *>
            IO.sleep(every) *> go(attempt + 1)
      }
    go(1)
  }

  private val JdbcUrl = "jdbc:[a-z0-9]+://[^\\s)'\"]*".r
  private val DbUser = "(?i)for user '[^']*'".r

  /** ログに出す文から、接続先（JDBC の URL）と DB のユーザー名を伏せる. */
  def redact(msg: String | Null): String =
    DbUser.replaceAllIn(JdbcUrl.replaceAllIn(String.valueOf(msg), "jdbc:***"), "for user '***'")

  /** 再試行して直るかもしれない失敗か（DB の状態と合わない・検証の失敗は直らない）. */
  def retryable(e: Throwable): Boolean =
    e match {
      case a: AppError => a.code != LibErrorCode.MigrationConflict
      case _: org.flywaydb.core.api.exception.FlywayValidateException => false
      case _ => true
    }

  private def codeOf(e: Throwable): ErrorCode =
    e match {
      case a: AppError => a.code
      case _ => LibErrorCode.MigrationConflict
    }

  /**
   * すでにある・合わない、を表す SQLSTATE（42701 列, 42P07 表・索引, 42710 オブジェクト, 42P06 スキーマ, 42723 関数,
   * 42P16 表の定義の誤り）. 移行の SQL が DB の今の状態と食い違っているので、再試行しても直らない.
   */
  private val conflictStates = Set("42701", "42P07", "42710", "42P06", "42723", "42P16")

  /** Flyway の失敗を、DB の状態と合わないもの（MigrationConflict）とそれ以外（そのまま）に分ける. */
  private[db] def classify(e: FlywayException): Throwable =
    sqlState(e) match {
      case Some(st) if conflictStates(st) =>
        AppError(
          LibErrorCode.MigrationConflict,
          Some(
            s"SQLSTATE $st: ${firstLine(e.getMessage)} " +
              "（移行の変更が DB に残っているのに flyway_schema_history に行が無い可能性があります. " +
              "実際の表と履歴を比べ、変更を戻すか、確かめたうえで履歴の行を足してください）"
          ),
          Some(e)
        )
      case _ => e
    }

  /** 例外の連なりの中の、最初の SQLSTATE. */
  private[db] def sqlState(e: Throwable): Option[String] =
    Iterator.iterate[Throwable | Null](e)(t => t.nn.getCause).takeWhile(_ != null).take(20).collectFirst {
      case s: SQLException if s.getSQLState != null => s.getSQLState
    }

  private def firstLine(s: String | Null): String = String.valueOf(s).linesIterator.find(_.trim.nonEmpty).getOrElse("")

  /** 接続先がプライマリか（読み取り専用のレプリカに流さない）. */
  private def ensurePrimary(ds: DataSource, when: String): Unit = {
    val c = ds.getConnection()
    try {
      val rs = c.createStatement().executeQuery("select pg_is_in_recovery()")
      rs.next()
      if rs.getBoolean(1) then
        throw AppError(LibErrorCode.MigrateNotPrimary, s"マイグレーションの${when}: 接続先がレプリカです")
    } finally c.close()
  }

  /**
   * 接続のプール。
   * telemetry: SQL ごとにトレースの子のスパンと所要時間のメトリクスを残す（SQL の文は ? のままで、値は載せない）。
   * startWithoutDb: 起動の時点でプライマリが見つからなくても（フェイルオーバーの最中など）起動を続け、後からつなぐ。
   */
  def transactor(cfg: DbConfig,
                 telemetry: Boolean = true,
                 startWithoutDb: Boolean = false): Resource[IO, HikariTransactor[IO]] = {
    val hc = new HikariConfig()
    hc.setJdbcUrl(cfg.url)
    hc.setUsername(cfg.user)
    hc.setPassword(cfg.password)
    hc.setMaximumPoolSize(cfg.maxPoolSize)
    hc.setDriverClassName("org.postgresql.Driver")
    // Patroni のフェイルオーバー対策: 接続待ちを短くし、切れた接続は早めに検出して張り直す。
    // URL は複数ホスト + targetServerType=primary を想定（例: jdbc:postgresql://db1,db2,db3/skea?targetServerType=primary）
    hc.setConnectionTimeout(5000)
    hc.setValidationTimeout(3000)
    hc.setKeepaliveTime(60000)
    hc.setMaxLifetime(600000)
    if startWithoutDb then hc.setInitializationFailTimeout(-1)
    HikariTransactor.fromHikariConfig[IO](hc, Option.when(telemetry)(sbirds.observe.DbTelemetry.logHandler))
  }

  /** 書き込める DB（プライマリ）につながっているか（ヘルスチェック用。sbirds.http.Health に渡す）。 */
  def isPrimary(xa: Transactor[IO]): IO[Boolean] =
    sql"select not pg_is_in_recovery()".query[Boolean].unique.transact(xa)

  /** DB につながるか（プライマリかどうかは見ない）。 */
  def ping(xa: Transactor[IO]): IO[Boolean] = sql"select 1".query[Int].unique.transact(xa).as(true)
}

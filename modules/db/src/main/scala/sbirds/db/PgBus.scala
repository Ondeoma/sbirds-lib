package sbirds.db

import cats.effect.*
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import org.postgresql.PGConnection
import sbirds.shared.{ErrorCode, LibErrorCode}

import java.sql.{Connection, DriverManager}
import scala.concurrent.duration.*

/**
 * PostgreSQL の LISTEN/NOTIFY によるノード間のメッセージ（Redis などを使わずに済ませるため）.
 * 受け取る側は専用の JDBC の接続を張り、切れたら（DB のフェイルオーバーなど）張り直して onConnect を呼ぶ.
 * 切れている間の通知は失われるので、受け取る側は onConnect で状態を取り直すこと.
 * handlerFailed・disconnected はログに出すコード（省くと sbirds-lib のコード. サービスのコードを渡してもよい）.
 */
final class PgBus(cfg: DbConfig,
                  xa: Transactor[IO],
                  handlerFailed: ErrorCode = LibErrorCode.BusHandlerFailed,
                  disconnected: ErrorCode = LibErrorCode.BusListenerDisconnected) {

  /** ペイロードは 8000 バイト未満にすること（PostgreSQL の制限）. */
  def publish(channel: String, payload: String): IO[Unit] =
    sql"select count(*) from (select pg_notify($channel, $payload)) t".query[Long].unique.transact(xa).void

  private def connect: Resource[IO, Connection] =
    Resource.make(IO.blocking {
      val p = new java.util.Properties()
      p.setProperty("user", cfg.user)
      p.setProperty("password", cfg.password)
      p.setProperty("tcpKeepAlive", "true")
      DriverManager.getConnection(cfg.url, p)
    })(c => IO.blocking(c.close()).handleError(_ => ()))

  /** channels を購読し続ける（キャンセルされるまで終わらない）. handle は (チャネル, ペイロード). */
  def subscribe(channels: List[String], onConnect: IO[Unit])(handle: (String, String) => IO[Unit]): IO[Nothing] = {
    val once: IO[Unit] = connect.use { c =>
      val pg = c.unwrap(classOf[PGConnection])
      IO.blocking {
        val st = c.createStatement()
        try channels.foreach(ch => st.execute("LISTEN \"" + ch.replace("\"", "") + "\""))
        finally st.close()
      } *> onConnect *> {
        // 1 秒ごとに通知を待つ. 接続が切れていれば例外になり、外側でつなぎ直す
        val poll: IO[Unit] = IO.blocking(Option(pg.getNotifications(1000)).toList.flatten).flatMap { ns =>
          ns.traverse_(n =>
            handle(n.getName, n.getParameter).handleErrorWith(e =>
              sbirds.observe.Log.report(handlerFailed, e.toString, e)
            )
          )
        } *> IO.blocking {
          // getNotifications(timeout) は切れたことに気付かないことがあるので、軽い問い合わせで確かめる
          val st = c.createStatement()
          try st.execute("select 1")
          finally st.close()
        }
        poll.foreverM
      }
    }
    Periodic.run(Duration.Zero, 2.seconds, disconnected)(once)
  }
}

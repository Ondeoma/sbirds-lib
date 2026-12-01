package sbirds.db

import cats.effect.*
import doobie.*
import doobie.implicits.*
import sbirds.shared.{ErrorCode, LibErrorCode}

import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.duration.*

/** 複数台の構成のノード（ID と、ほかのノードから届く URL）. */
final case class ClusterNode(id: String, url: String)

/**
 * 複数台の構成の設定. internalUrl はほかのノードから届くこのノードの URL（例: http://10.0.0.11:8080）.
 * secret はノード間の通信の印（全ノード共通. 外からノードを装えないようにする）.
 */
final case class ClusterConfig(nodeId: String,
                               internalUrl: String,
                               secret: String,
                               heartbeatEvery: FiniteDuration = 5.seconds,
                               deadAfter: FiniteDuration = 15.seconds) {

  /** ノード間の要求に付いた秘密値が合うか（かかる時間で中身が漏れないように比べる）. */
  def authorized(presented: String): Boolean =
    java.security.MessageDigest.isEqual(presented.getBytes(UTF_8), secret.getBytes(UTF_8))
}

object ClusterConfig {

  /**
   * 環境変数から読む: NODE_URL（ほかのノードから届くこのノードの URL）を設定すると複数台の構成になる.
   * CLUSTER_SECRET（16 文字以上. 全ノード共通）は必須. NODE_ID の既定はホスト名. NODE_URL がなければ None（1 台）.
   */
  def fromEnv(env: String => Option[String] = sys.env.get): Either[String, Option[ClusterConfig]] = {
    def opt(n: String) = env(n).map(_.trim).filter(_.nonEmpty)
    opt("NODE_URL") match {
      case None => Right(None)
      case Some(url) if !url.startsWith("http://") && !url.startsWith("https://") =>
        Left("NODE_URL は http:// か https:// で始まる URL にしてください")
      case Some(url) =>
        opt("CLUSTER_SECRET") match {
          case Some(s) if s.length >= 16 && !s.toLowerCase.contains("change-me") =>
            Right(Some(ClusterConfig(
              nodeId = opt("NODE_ID").getOrElse(java.net.InetAddress.getLocalHost.getHostName).take(100),
              internalUrl = url.stripSuffix("/"),
              secret = s
            )))
          case _ => Left("NODE_URL を設定したときは CLUSTER_SECRET（16 文字以上のランダムな値. 全ノード共通）も設定してください")
        }
    }
  }
}

/**
 * ノードの登録（ハートビート）. 表は各サービスのマイグレーションで作る:
 * {{{
 * create table cluster_node (
 *   node_id      text primary key,
 *   internal_url text not null,
 *   started_at   timestamptz not null default now(),
 *   heartbeat_at timestamptz not null default now()
 * );
 * }}}
 */
final class ClusterStore(xa: Transactor[IO]) {

  def heartbeat(id: String, url: String): IO[Unit] =
    sql"""insert into cluster_node (node_id, internal_url) values ($id, $url)
          on conflict (node_id) do update set internal_url = excluded.internal_url, heartbeat_at = now()""".update.run
      .transact(xa).void

  /** deadAfter 以内にハートビートのあったノード（ID 順）. */
  def alive(deadAfter: FiniteDuration): IO[List[ClusterNode]] = {
    val secs = deadAfter.toSeconds.toInt
    sql"""select node_id, internal_url from cluster_node
          where heartbeat_at > now() - make_interval(secs => $secs) order by node_id"""
      .query[ClusterNode].to[List].transact(xa)
  }

  def remove(id: String): IO[Unit] =
    sql"delete from cluster_node where node_id = $id".update.run.transact(xa).void
}

/**
 * 生きているノードの一覧. DB のハートビートで判断する（etcd などは使わない）.
 * ログのコードは、サービスのものに替えられる（PgBus と同じ）.
 */
final class Cluster(val cfg: ClusterConfig,
                    store: ClusterStore,
                    heartbeatFailed: ErrorCode = LibErrorCode.ClusterHeartbeatFailed,
                    leaveFailed: ErrorCode = LibErrorCode.ClusterLeaveFailed,
                    refreshFailed: ErrorCode = LibErrorCode.ClusterRefreshFailed) {

  private val nodes: Ref[IO, List[ClusterNode]] = Ref.unsafe(Nil)

  def self: String = cfg.nodeId

  /** 生きているノード（自分を含む. ID 順）. */
  def aliveNodes: IO[List[ClusterNode]] = nodes.get

  /** ハートビートを打ち、生きているノードの一覧が変わったら onChange（前の一覧, 今の一覧）を呼ぶ. */
  def loop(onChange: (List[ClusterNode], List[ClusterNode]) => IO[Unit]): IO[Nothing] = {
    val tick =
      for {
        _ <- store.heartbeat(cfg.nodeId, cfg.internalUrl)
        now <- store.alive(cfg.deadAfter)
        old <- nodes.getAndSet(now)
        _ <- IO.whenA(old != now)(
          sbirds.observe.Log.println(s"[cluster] ${cfg.nodeId}: alive nodes = ${now.map(_.id).mkString(", ")}") *>
            onChange(old, now)
        )
      } yield ()
    Periodic.run(Duration.Zero, cfg.heartbeatEvery, heartbeatFailed)(tick)
  }

  /** 止めるときに登録を消し、ほかのノードがすぐに気づけるようにする. */
  def leave: IO[Unit] =
    store.remove(cfg.nodeId).handleErrorWith(e => sbirds.observe.Log.report(leaveFailed, e.toString, e))

  /**
   * 起動時: 生きているノードの一覧だけを読む（自分の登録は、HTTP のサーバーが待ち受けを始めてから loop で行う.
   * 先に登録すると、ほかのノードがまだつなげないこのノードに送ってしまうため）.
   */
  def refresh: IO[Unit] =
    store.alive(cfg.deadAfter).flatMap(nodes.set).handleErrorWith(e =>
      sbirds.observe.Log.report(refreshFailed, e.toString, e)
    )
}

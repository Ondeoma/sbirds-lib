package sbirds.http

import com.comcast.ip4s.{Host, ipv4}

/**
 * 環境変数からの設定の読み取り（各サービスの Config.scala で使う）. 値は前後の空白を除き、空なら「無い」として扱う.
 * {{{
 * import sbirds.http.Env.*
 * val port = int("HTTP_PORT").getOrElse(8080)
 * }}}
 * テストでは `new Env(Map("A" -> "1").get)` のように読み取り元を差し替えられる.
 */
class Env(read: String => Option[String]) {
  def opt(name: String): Option[String] = read(name).map(_.trim).filter(_.nonEmpty)
  def int(name: String): Option[Int] = opt(name).flatMap(_.toIntOption)
  def long(name: String): Option[Long] = opt(name).flatMap(_.toLongOption)

  /** true（大文字・小文字は問わない）のときだけ true. */
  def enabled(name: String): Boolean = opt(name).exists(_.equalsIgnoreCase("true"))

  /** false と書いたときだけ true（既定が有効な設定を切るとき）. */
  def disabled(name: String): Boolean = opt(name).exists(_.equalsIgnoreCase("false"))

  /** true / false. 無ければ default（true でも false でもない値は false）. */
  def bool(name: String, default: Boolean): Boolean = opt(name).map(_.equalsIgnoreCase("true")).getOrElse(default)

  def required(name: String): Either[String, String] = opt(name).toRight(s"環境変数 $name を設定してください")

  /** カンマか空白で区切った一覧. */
  def list(name: String): List[String] = opt(name).toList.flatMap(_.split("[,\\s]+").map(_.trim).filter(_.nonEmpty))

  /**
   * 待ち受けるアドレス（BIND_HOST）. 無ければ、開発用のログインのときは 127.0.0.1（外から届かないように）、それ以外は 0.0.0.0.
   * 前からある別の名前（skiwi・skereru の HTTP_BIND など）は legacy に並べると、BIND_HOST が無いときに順に読む.
   * IP アドレスかホスト名でなければ Left.
   */
  def bindHost(devLogin: Boolean, legacy: String*): Either[String, Host] = ("BIND_HOST" +: legacy).iterator.flatMap(n =>
    opt(n).map(n -> _)
  ).nextOption() match {
    case None => Right(if devLogin then Env.Loopback else Env.AnyHost)
    case Some((n, h)) => Host.fromString(h).toRight(s"$n は IP アドレスかホスト名で書いてください")
  }

  /**
   * ノードの名前（NODE_ID. JobLock の持ち主・ヘルスチェックの応答などに使う. ノードごとに違う値）.
   * 無ければホスト名に乱数の 8 文字を足す（呼ぶたびに変わるので、起動時に 1 回だけ読んで覚える）. 100 文字まで.
   */
  def nodeId: String =
    opt("NODE_ID").getOrElse(Env.hostName + "-" + java.util.UUID.randomUUID().toString.take(8)).take(100)

  /**
   * DEV_LOGIN（開発用のログイン）が有効か. 名前だけでだれにでも（管理者にも）なれるので、公開 URL が手元（Env.localUrl）のときか、
   * プレビュー（`DEPLOY_ENV=preview`. sweka が渡す. 入口で sweka のログインを通った人しか届かない）のときだけ使える.
   * true なのにどちらでもなければ Left（設定の誤りとして起動させない）.
   */
  def devLogin(publicUrl: String): Either[String, Boolean] =
    if !enabled("DEV_LOGIN") then Right(false)
    else
      Either.cond(
        Env.localUrl(publicUrl) || opt("DEPLOY_ENV").contains(Env.Preview),
        true,
        s"DEV_LOGIN は PUBLIC_URL が localhost か、DEPLOY_ENV=${Env.Preview} のときだけ使えます"
      )
}

object Env extends Env(sys.env.get) {

  /** プレビュー（sweka が作る一時的な環境）を表す DEPLOY_ENV の値. */
  val Preview = "preview"

  /** 待ち受けのアドレスの既定（bindHost）: 開発用のログインのとき・それ以外. */
  val Loopback: Host = ipv4"127.0.0.1"
  val AnyHost: Host = ipv4"0.0.0.0"

  /** このマシンのホスト名（引けなければ node）. */
  def hostName: String = scala.util.Try(java.net.InetAddress.getLocalHost.getHostName).getOrElse("node")

  /** 手元の URL か（ホストが localhost・127.0.0.1・[::1]・*.localhost）. */
  def localUrl(url: String): Boolean =
    scala.util.Try(java.net.URI.create(url.trim).getHost).toOption.flatMap(Option(_)).map(_.toLowerCase)
      .exists(h => Set("localhost", "127.0.0.1", "[::1]").contains(h) || h.endsWith(".localhost"))
}

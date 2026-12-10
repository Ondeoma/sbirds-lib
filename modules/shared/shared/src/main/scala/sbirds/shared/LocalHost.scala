package sbirds.shared

/** 手元（開発用のマシン）のホストの判定. サーバーと画面（Scala.js）で同じ見方をする. */
object LocalHost {

  /** 手元のホスト名か（localhost・127.0.0.1・::1・*.localhost. [::1] のような角括弧は外して比べる. 大文字・小文字は問わない）. */
  def is(host: String): Boolean = {
    val h = host.trim.toLowerCase.stripPrefix("[").stripSuffix("]")
    h == "localhost" || h == "127.0.0.1" || h == "::1" || h.endsWith(".localhost")
  }
}

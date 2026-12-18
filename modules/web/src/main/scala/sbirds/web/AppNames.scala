package sbirds.web

import io.github.ondeoma.scalactive.ScalactiveConfig
import io.github.ondeoma.scalactive.components.ComponentManager.*
import io.github.ondeoma.scalactive.reactive.CRV
import org.scalajs.dom

/**
 * sbirds のアプリの表示名（sruru に登録したアプリケーションの名前. グループごとの上書きを反映済み）.
 * /api/me の appNames を set で入れる. 設定が無いときは、それぞれのサービスの名前（slug）のまま.
 * 画面では `{{ AppNames.self }}`・`{{ AppNames.of("stui") }}`（変わると描き直される）、Scala では `AppNames.nameOf("stui")`.
 * ロゴ（sruru のアプリケーションのアイコン、またはグループごとの上書き）は `:src="AppNames.logo(&quot;/logo.svg&quot;).v"`
 * のように、設定が無いときのサービスのロゴを渡して使う. タブのアイコン（favicon）も、set のときにそのロゴにする.
 */
object AppNames {

  private val names: RV[Map[String, String]] = RV(Map.empty)
  private var service: String = ""

  /** タブの題名に入れているこのサービスの名前（最初は slug. サーバーが index.html に表示名を入れていればそれ）. */
  private var shown: String = ""

  /**
   * 起動時にサービス自身の名前（slug. 例: "skea"）を決める. 各サービスの Main で、ScalactiveConfig.titleTemplate を決めた後に呼ぶ.
   * サーバーが index.html の <title> を表示名にしていれば（Spa.indexPage）、読み込んだ直後からその名前で題名を作る.
   */
  def init(slug: String): Unit = {
    service = slug
    shown = slug
    val t = dom.document.title.trim
    if (t.nonEmpty && t != slug) retitle(t)
  }

  /** /api/me の appNames を入れる. タブの題名も自身の表示名にする. */
  def set(m: Map[String, String]): Unit = {
    names := m
    Sso.set(m)
    retitle(selfOf(m))
    selfLogo(m).foreach(relogo)
  }

  /**
   * タブのアイコン（<link rel="icon">）を url にする（sruru のアプリケーションのアイコン）. 形式は url の先に任せるので
   * type・sizes は外す. サーバーが index.html を差し替えていれば（Spa.indexPage）、読み込んだ直後から同じ url になっている.
   */
  def relogo(url: String): Unit = {
    val u = url.trim
    if (u.nonEmpty) {
      val ls = dom.document.querySelectorAll("link[rel~='icon']").toList.map(_.asInstanceOf[dom.Element])
      // 未読の印（Badge）を描いているときは href が描いた画像なので、元のアイコンの URL で比べる
      if (ls.exists(l => Option(l.getAttribute(Badge.BaseAttr)).getOrElse(l.getAttribute("href")) != u)) {
        ls.foreach { l => l.removeAttribute("type"); l.removeAttribute("sizes") }
        Badge.rebase(u)
      }
    }
  }

  private def selfLogo(m: Map[String, String]): Option[String] =
    m.get("_logo:_self").orElse(m.get("_logo:" + service)).map(_.trim).filter(_.nonEmpty)

  /**
   * タブの題名（とブックマークの既定の名前）を、このサービスの表示名 name にする.
   * sruru のように appNames を使わないサービスは、表示名が分かったときにこれだけを呼ぶ.
   */
  def retitle(name: String): Unit = {
    val s = name.trim
    if (s.nonEmpty) {
      ScalactiveConfig.titleTemplate = "%s | " + s
      ScalactiveConfig.defaultTitle = Some(s)
      if (shown.nonEmpty && s != shown) dom.document.title = dom.document.title.replace(shown, s)
      shown = s
    }
  }

  private def selfOf(m: Map[String, String]): String =
    m.get("_self").orElse(m.get(service)).filter(_.trim.nonEmpty).getOrElse(service)

  /** このサービス自身の表示名（ヘッダーなど）. */
  def self: CRV[String] = names.mapC(selfOf)

  /** slug のアプリの表示名（例: of("stui")）. */
  def of(slug: String): CRV[String] = names.mapC(m => nameIn(m, slug))

  /** いまの値（Scala のコードで文言に入れるとき）. */
  def nameOf(slug: String): String = nameIn(names.v, slug)

  def selfName: String = selfOf(names.v)

  /** このサービスの slug（init で決めたもの. 例: "skea"）. */
  def slug: String = service

  /** このサービス自身のロゴの URL（なければ default. 例: logo("/logo.svg")）. */
  def logo(default: String): CRV[String] =
    names.mapC(m => selfLogo(m).getOrElse(default))

  /** slug のアプリのロゴの URL（なければ default）. */
  def logoOf(slug: String, default: String): CRV[String] = names.mapC(_.getOrElse("_logo:" + slug, default))

  private def nameIn(m: Map[String, String], slug: String): String = m.get(slug).filter(_.trim.nonEmpty).getOrElse(slug)
}

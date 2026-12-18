package sbirds.web

import io.circe.Decoder
import io.github.ondeoma.scalactive.components.ComponentManager.*
import io.github.ondeoma.scalactive.reactive.CRV
import org.scalajs.dom

import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js
import scala.scalajs.js.URIUtils.encodeURIComponent
import scala.util.Try

/** sruru でこのブラウザがログインしているアカウント（sub はこのサービスに渡される値）. */
final case class SsoAccount(sub: String,
                            name: String,
                            email: Option[String],
                            avatarUrl: Option[String],
                            active: Boolean,
                            allowed: Boolean)
  derives Decoder {
  def person: Person = Person(sub, name, avatarUrl)
}

private final case class SsoAccounts(active: Option[String], accounts: List[SsoAccount]) derives Decoder

/** sruru のポータルに出るアプリ（ヘッダーのアプリの切り替え. parts/AppSwitcher）. URL は開く先、アイコンは sruru の URL. */
final case class SsoApp(slug: String, name: String, iconUrl: Option[String], launchUrl: Option[String]) derives Decoder

/**
 * sruru で使用中のアカウントに合わせる・アカウントを切り替える.
 *  - AppNames.set（/api/me の appNames）で呼ばれ、sruru の /api/sso/accounts に問い合わせる.
 *    sruru で使用中のアカウントが、このサービスでログインしているアカウントと違えば、そのアカウントで入り直す（/auth/login?login_hint=）.
 *  - 画面に戻ってきたとき（別のタブで sruru のアカウントを切り替えた後など）にも確かめる.
 *  - ヘッダーのメニュー（parts/AccountSwitcher）で、ほかのアカウントへの切り替え・アカウントの追加をする.
 *  - ヘッダーのアプリの切り替え（parts/AppSwitcher）に、sruru のポータルと同じアプリの一覧（/api/sso/apps）を出す.
 *  - ゲストでも開ける画面では、ログインしていないときに signInIfActive で sruru のアカウントを確かめて入る.
 * ID トークンに iss・aud・sub が無い（開発用のログイン・API キー）ときは何もしない.
 */
object Sso {

  /** このブラウザで sruru にログインしているアカウント（自分を含む）. */
  val accounts: RV[List[SsoAccount]] = RV(Nil)

  private var info: Option[(String, String, String)] = None // (iss, aud, sub)
  private var last: Double = 0
  private var listening = false

  /** sruru のポータルに出るアプリ（使用中のアカウントが使えるもの. ポータルで並べ替えた順）. */
  val apps: RV[List[SsoApp]] = RV(Nil)

  /** sruru のポータルの URL（sruru のアカウントを確かめられないときは None）. */
  def portalUrl: Option[String] = info.map(_._1.stripSuffix("/") + "/")

  /** 自分以外の、このサービスを使えるアカウント. */
  def others: CRV[List[SsoAccount]] = accounts.mapC(_.filter(a => a.allowed && !info.exists(_._3 == a.sub)))

  /** sruru のアカウントを確かめられるか（メニューに「アカウントを追加」を出すか）. */
  def enabled: CRV[Boolean] = accounts.mapC(_ => info.isDefined)

  /** /api/me の appNames を受け取る（AppNames.set から呼ばれる）. */
  private[web] def set(m: Map[String, String]): Unit = {
    val next = for { i <- m.get("_sso:iss"); a <- m.get("_sso:aud"); s <- m.get("_sso:sub") } yield (i, a, s)
    if (next != info) { info = next; last = 0; check() }
    if (!listening) {
      listening = true
      dom.document.addEventListener("visibilitychange", (_: dom.Event) => if (!dom.document.hidden) check())
    }
  }

  /** sruru に問い合わせる（10 秒に 1 回まで）. 使用中のアカウントが違えば入り直す. */
  def check(): Unit = info.foreach { (iss, aud, sub) =>
    val now = js.Date.now()
    if (now - last >= 10000) {
      last = now
      fetchAccounts(iss, aud) { r =>
        accounts := r.accounts
        r.active.filter(_ != sub).foreach(follow)
      }
      fetchJson[List[SsoApp]](iss, "/api/sso/apps?client_id=" + encodeURIComponent(aud))(apps := _)
    }
  }

  /**
   * ログインしていない（ゲストでも開ける画面の）とき: sruru でこのサービスを使えるアカウントを使用中なら、そのアカウントで入る.
   * sruru のポータルから開いたときに、ログインの操作をしなくても入れるようにする. sruru にログインしていなければ何もしない（ゲストのまま）.
   * iss・aud は IdP の issuer と、このサービスの client_id.
   */
  def signInIfActive(iss: String, aud: String): Unit =
    fetchAccounts(iss, aud)(_.active.foreach(follow))

  private def fetchAccounts(iss: String, aud: String)(f: SsoAccounts => Unit): Unit =
    fetchJson[SsoAccounts](iss, "/api/sso/accounts?client_id=" + encodeURIComponent(aud))(f)

  /** sruru の API を、sruru の Cookie を付けて読む（読めなければ何もしない. sruru が古く API が無いときも）. */
  private def fetchJson[A: Decoder](iss: String, path: String)(f: A => Unit): Unit = {
    val i = new dom.RequestInit {}
    i.method = dom.HttpMethod.GET
    i.credentials = dom.RequestCredentials.include
    dom.fetch(iss.stripSuffix("/") + path, i).toFuture.flatMap(r =>
      r.text().toFuture.map(t => if (r.ok) Some(t) else None)
    )
      .recover(_ => None)
      .foreach(_.flatMap(t => io.circe.parser.decode[A](t).toOption).foreach(f))
  }

  /** sruru で使用中のアカウントで入り直す（同じアカウントへは 1 分に 1 回まで. 入れないときに繰り返さないため）. */
  private def follow(active: String): Unit = {
    val key = "sbirds.sso.follow"
    val now = js.Date.now()
    val prev = Try(Option(dom.window.sessionStorage.getItem(key))).toOption.flatten.map(_.split(' ').toList)
    val recent = prev.exists {
      case List(s, at) => s == active && at.toDoubleOption.exists(now - _ < 60000)
      case _ => false
    }
    if (!recent) {
      Try(dom.window.sessionStorage.setItem(key, s"$active $now"))
      switchTo(active)
    }
  }

  private def here: String = {
    val l = dom.window.location
    l.pathname + l.search + l.hash
  }

  /** そのアカウントでこのサービスに入り直す（sruru でもそのアカウントを使用中にする）. */
  def switchTo(sub: String): Unit =
    dom.window.location.assign(
      "/auth/login?login_hint=" + encodeURIComponent(sub) + "&returnTo=" + encodeURIComponent(here)
    )

  /** アカウントを選ぶ・追加する（sruru のアカウントの選択の画面へ）. */
  def addAccount(): Unit =
    dom.window.location.assign("/auth/login?prompt=select_account&returnTo=" + encodeURIComponent(here))
}

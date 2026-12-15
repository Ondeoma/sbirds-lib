package sbirds.web

import org.scalajs.dom

import scala.scalajs.js

/**
 * 未読の数を、画面の外から見えるように出す. 各サービスは、未読の数が変わるたびに `Badge.set(n)` を呼ぶだけでよい.
 * 数のない印（未読はあるが数えるものがないとき）は `Badge.set(0, dot = true)`（題名に「(•) 」、アイコンに小さな赤い丸）.
 *   - タブの題名の頭に「(n) 」を付ける（画面が題名を変えても付け直す）
 *   - タブのアイコン（favicon）の右上に、赤い丸と数を描く（9 を超えたら「9+」）
 *   - インストールした Web アプリ（Dock・タスクバー）のアイコンに数を出す（Badging API. 対応するブラウザだけ）
 * 画面を閉じている間は、Service Worker（sw.js）がプッシュ通知を受けたときにアプリのアイコンに印を付ける.
 */
object Badge {

  private var count = 0
  private var dot = false
  private var installed = false
  private var drawing = 0
  private val Prefix = "^\\((\\d+|•)\\) ".r

  /** 元のアイコンの URL を覚えておく属性（AppNames.relogo がロゴに替えたときも、ここを書き換える）. */
  private[web] val BaseAttr = "data-badge-base"

  /** 未読の数を n にする（0 なら印を消す. dot なら 0 のときに数のない印を出す）. */
  def set(n: Int, dot: Boolean = false): Unit = {
    val v = math.max(0, n)
    val d = dot && v == 0
    if (!installed) install()
    if (v != count || d != this.dot) {
      count = v
      this.dot = d
      retitle()
      redraw()
      appBadge()
    }
  }

  def current: Int = count

  /** 印が出ているか（数か、数のない印）. */
  private def shown: Boolean = count > 0 || dot

  /** アプリのアイコンを今の数に合わせる（未読の数を持たないサービスでも、プッシュ通知で付いた印を消す. Pwa.register が呼ぶ）. */
  def sync(): Unit = appBadge()

  // ---------------------------------------------------------------- タブの題名

  private def retitle(): Unit = {
    val base = Prefix.replaceFirstIn(dom.document.title, "")
    val want = if (count > 0) s"($count) $base" else if (dot) s"(•) $base" else base
    if (dom.document.title != want) dom.document.title = want
  }

  /** 画面が題名を変えたら（画面の移動など）、未読の数を付け直す. */
  private def install(): Unit = {
    installed = true
    val obs = new dom.MutationObserver((_, _) => retitle())
    Option(dom.document.querySelector("title")).foreach(t =>
      obs.observe(t, new dom.MutationObserverInit { childList = true; characterData = true; subtree = true })
    )
  }

  // ---------------------------------------------------------------- タブのアイコン

  private def links: List[dom.Element] =
    dom.document.querySelectorAll("link[rel~='icon']").toList.map(_.asInstanceOf[dom.Element])

  /** 元のアイコンの URL（印を描く前のもの）. */
  private def baseOf(l: dom.Element): String =
    Option(l.getAttribute(BaseAttr)).getOrElse(Option(l.getAttribute("href")).getOrElse(""))

  /** 元のアイコンを url に替える（AppNames.relogo から呼ぶ）. 印が出ていれば描き直す. */
  private[web] def rebase(url: String): Unit = {
    links.foreach { l =>
      l.setAttribute(BaseAttr, url)
      if (!shown) l.setAttribute("href", url)
    }
    if (shown) redraw()
  }

  /**
   * 元のアイコンに印を重ねた画像を作って、アイコンを差し替える. 元のアイコンが別のオリジンにあって読めない（CORS を許していない）
   * ときは、アイコンには印を付けない（題名とアプリのアイコンには出る）.
   */
  private def redraw(): Unit = {
    drawing += 1
    val mine = drawing
    val ls = links
    ls.foreach(l => if (l.getAttribute(BaseAttr) == null) l.setAttribute(BaseAttr, baseOf(l)))
    val base = ls.headOption.map(baseOf).getOrElse("")
    if (!shown || base.isEmpty) ls.foreach(l => l.setAttribute("href", baseOf(l)))
    else {
      val img = dom.document.createElement("img").asInstanceOf[dom.HTMLImageElement]
      val abs = new dom.URL(base, dom.window.location.href)
      if (abs.origin != dom.window.location.origin) img.setAttribute("crossorigin", "anonymous")
      img.onload =
        (_: dom.Event) => if (mine == drawing) paint(img).foreach(u => ls.foreach(l => l.setAttribute("href", u)))
      img.src = abs.href
    }
  }

  private def paint(img: dom.HTMLImageElement): Option[String] = scala.util.Try {
    val size = 64
    val c = dom.document.createElement("canvas").asInstanceOf[dom.HTMLCanvasElement]
    c.width = size
    c.height = size
    val g = c.getContext("2d").asInstanceOf[dom.CanvasRenderingContext2D]
    g.drawImage(img, 0, 0, size, size)
    val r = if (count > 0) 17.0 else 11.0
    val (x, y) = (size - r - 1, r + 1)
    g.beginPath()
    g.arc(x, y, r, 0, 2 * math.Pi)
    g.fillStyle = "#e5484d"
    g.fill()
    g.lineWidth = 3
    g.strokeStyle = "#ffffff"
    g.stroke()
    if (count > 0) {
      val label = if (count > 9) "9+" else count.toString
      g.fillStyle = "#ffffff"
      g.font = s"bold ${if (label.length > 1) 20 else 24}px sans-serif"
      g.textAlign = "center"
      g.textBaseline = "middle"
      g.fillText(label, x, y + 1)
    }
    c.toDataURL("image/png")
  }.toOption

  // ---------------------------------------------------------------- アプリのアイコン（Badging API）

  private def appBadge(): Unit = {
    val nav = dom.window.navigator.asInstanceOf[js.Dynamic]
    if (!js.isUndefined(nav.setAppBadge)) {
      val p = if (count > 0) nav.setAppBadge(count) else if (dot) nav.setAppBadge() else nav.clearAppBadge()
      if (!js.isUndefined(p)) p.asInstanceOf[js.Promise[Unit]].`catch`((_: Any) => ())
    }
  }
}

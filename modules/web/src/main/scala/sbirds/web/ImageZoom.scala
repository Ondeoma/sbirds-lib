package sbirds.web

import org.scalajs.dom

import scala.scalajs.js

/**
 * 本文（.rich）の画像をクリックすると、画面いっぱいに拡大して見せる.
 * [[Rich.directive]] が描くたびに [[bind]] を呼ぶ. リンクの中の画像（リンク先に移る）と、編集中の画像は対象にしない.
 * 拡大中は、クリック・Esc で閉じ、同じ本文に画像が複数あれば ←・→ で前後の画像に移る. 右上のボタンで画像を保存できる.
 */
object ImageZoom {

  private val BoundKey = "zoomBound"

  /** 拡大できる画像か（リンクの中・編集中のものは除く）. */
  private def zoomable(img: dom.HTMLImageElement): Boolean =
    img.closest("a, [contenteditable=true]") == null && img.src.nonEmpty && !img.classList.contains("cemoji")

  private def images(root: dom.Element): Seq[dom.HTMLImageElement] =
    root.querySelectorAll("img").toSeq.collect { case i: dom.HTMLImageElement if zoomable(i) => i }

  /** root の中の画像を拡大できるようにする（何度呼んでもよい）. */
  def bind(root: dom.Element): Unit = {
    images(root).foreach(_.style.cursor = "zoom-in")
    val el = root.asInstanceOf[dom.HTMLElement]
    if (el.dataset.get(BoundKey).isEmpty) {
      el.dataset(BoundKey) = "1"
      root.addEventListener(
        "click",
        (e: dom.MouseEvent) =>
          e.target match {
            case img: dom.HTMLImageElement if zoomable(img) && !e.ctrlKey && !e.metaKey =>
              e.preventDefault()
              e.stopPropagation()
              val all = images(root)
              open(all, math.max(all.indexOf(img), 0))
            case _ => ()
          }
      )
    }
  }

  private val NameRe = "[^/\\\\]+\\.[A-Za-z0-9]{2,5}".r

  /** 画像を保存させる. 名前は alt がファイル名ならそれ（サーバーが名前を付けて返せば、そちらになる）. ほかのサイトの画像は保存させられないので、新しいタブで開く. */
  private def save(img: dom.HTMLImageElement): Unit = {
    val url = new dom.URL(img.src, dom.window.location.href)
    if (url.protocol.startsWith("http") && url.origin != dom.window.location.origin)
      dom.window.open(img.src, "_blank", "noopener")
    else Dom.downloadUrl(img.src, if (NameRe.matches(img.alt)) img.alt else "")
  }

  private def button(label: String, title: String)(run: => Unit): dom.HTMLButtonElement = {
    val b = dom.document.createElement("button").asInstanceOf[dom.HTMLButtonElement]
    b.`type` = "button"
    b.textContent = label
    b.title = title
    b.style.cssText =
      "flex:none;background:rgba(0,0,0,.55);color:#fff;border:1px solid rgba(255,255,255,.35);border-radius:8px;" +
        "padding:.4rem .8rem;font-size:.88rem;cursor:pointer"
    b.addEventListener("click", (e: dom.MouseEvent) => { e.stopPropagation(); run })
    b
  }

  /** all の i 番目を拡大して見せる. */
  def open(all: Seq[dom.HTMLImageElement], start: Int): Unit = if (all.nonEmpty) {
    var i = start
    val overlay = dom.document.createElement("div").asInstanceOf[dom.HTMLElement]
    overlay.setAttribute("role", "dialog")
    overlay.setAttribute("aria-modal", "true")
    overlay.setAttribute("aria-label", "画像の拡大表示")
    overlay.style.cssText =
      "position:fixed;inset:0;z-index:10000;display:flex;align-items:center;justify-content:center;" +
        "background:rgba(0,0,0,.85);cursor:zoom-out;padding:3.6rem 1rem 2rem;box-sizing:border-box"
    val big = dom.document.createElement("img").asInstanceOf[dom.HTMLImageElement]
    big.style.cssText =
      "max-width:100%;max-height:100%;object-fit:contain;border-radius:4px;box-shadow:0 4px 24px rgba(0,0,0,.5);background:#fff"
    val counter = dom.document.createElement("div").asInstanceOf[dom.HTMLElement]
    counter.style.cssText =
      "position:absolute;bottom:.8rem;left:0;right:0;text-align:center;color:#fff;font-size:.85rem;opacity:.8;pointer-events:none"
    val name = dom.document.createElement("div").asInstanceOf[dom.HTMLElement]
    name.style.cssText =
      "flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:#fff;font-size:.9rem"
    val saveButton = button("⬇ ダウンロード", "この画像を保存する")(save(big))
    var onClose: () => Unit = () => ()
    val closeButton = button("✕", "閉じる（Esc）")(onClose())
    closeButton.setAttribute("aria-label", "閉じる")
    val bar = dom.document.createElement("div").asInstanceOf[dom.HTMLElement]
    bar.style.cssText =
      "position:absolute;top:0;left:0;right:0;display:flex;align-items:center;gap:.6rem;box-sizing:border-box;" +
        "padding:calc(.7rem + env(safe-area-inset-top)) 1rem .7rem"
    List(name, saveButton, closeButton).foreach(bar.appendChild(_))
    overlay.appendChild(big)
    overlay.appendChild(bar)
    if (all.size > 1) overlay.appendChild(counter)

    def show(): Unit = {
      val src = all(i)
      big.src = if (src.currentSrc.nonEmpty) src.currentSrc else src.src
      big.alt = src.alt
      name.textContent = src.alt
      counter.textContent = s"${i + 1} / ${all.size}"
    }

    val focused = dom.document.activeElement
    val bodyOverflow = dom.document.body.style.overflow
    // 拡大中のキーは、ほかの処理（モーダルを閉じる Esc・画面のショートカット）に渡さない
    lazy val onKey: js.Function1[dom.KeyboardEvent, Unit] = (e: dom.KeyboardEvent) => {
      e.key match {
        case "Escape" => close()
        case "ArrowRight" if all.size > 1 => i = (i + 1) % all.size; show()
        case "ArrowLeft" if all.size > 1 => i = (i - 1 + all.size) % all.size; show()
        case "Tab" => (if (dom.document.activeElement == saveButton) closeButton else saveButton).focus()
        case _ => ()
      }
      // Enter・スペースは、選んでいるボタンを押す
      if (e.key != "Enter" && e.key != " ") e.preventDefault()
      e.stopImmediatePropagation()
    }
    def close(): Unit = {
      dom.window.removeEventListener("keydown", onKey, true)
      dom.document.body.style.overflow = bodyOverflow
      overlay.remove()
      focused match {
        case el: dom.HTMLElement => el.focus()
        case _ => ()
      }
    }

    onClose = () => close()
    overlay.addEventListener("click", (e: dom.MouseEvent) => { e.stopPropagation(); close() })
    dom.window.addEventListener("keydown", onKey, true)
    dom.document.body.style.overflow = "hidden"
    show()
    dom.document.body.appendChild(overlay)
    closeButton.focus()
  }
}

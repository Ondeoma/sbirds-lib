package sbirds.web

import org.scalajs.dom

import scala.scalajs.js

/** DOM のイベント・クリップボード・ファイルの補助. */
object Dom {

  /** 入力欄（input・select・textarea）の値. */
  def value(e: dom.Event): String = e.target.asInstanceOf[js.Dynamic].value.asInstanceOf[String]

  /**
   * 日本語などの変換中のキーか（変換を確定する Enter など）. 候補の選択・送信に使わないこと.
   * Safari は確定の Enter で isComposing を false にするため、keyCode 229 でも見分ける.
   */
  def composing(e: dom.Event): Boolean =
    e.asInstanceOf[js.Dynamic].isComposing.asInstanceOf[js.UndefOr[Boolean]].getOrElse(false) ||
      e.asInstanceOf[dom.KeyboardEvent].keyCode == 229

  def checked(e: dom.Event): Boolean = e.target.asInstanceOf[dom.HTMLInputElement].checked

  /** 入力欄（input・textarea・select・contenteditable）で打っている最中か（ショートカットを無視するため）. */
  def isTyping(e: dom.Event): Boolean = e.target match {
    case el: dom.HTMLElement =>
      val t = el.tagName.toLowerCase
      t == "input" || t == "textarea" || t == "select" || el.isContentEditable
    case _ => false
  }

  /** 押した要素の下に、スクロールする枠（なければ画面）の端までどれだけ余白があるか（px）. メニューを上下どちらに開くかに使う. */
  def spaceBelow(e: dom.Event): Double = {
    val el = e.currentTarget.asInstanceOf[dom.HTMLElement]
    val bottom = el.getBoundingClientRect().bottom
    def scroller(n: dom.HTMLElement): Option[dom.HTMLElement] =
      if (n == null) None
      else {
        val oy = dom.window.getComputedStyle(n).overflowY
        if (oy == "auto" || oy == "scroll") Some(n) else scroller(n.parentElement)
      }
    val limit =
      scroller(el.parentElement).map(_.getBoundingClientRect().bottom).getOrElse(dom.window.innerHeight.toDouble)
    limit - bottom
  }

  /**
   * 開いた一覧などを、画面と、はみ出しを隠す親（スレッドの欄など）の内側に収める（狭ければ幅を縮め、横にずらす）.
   * 何度呼んでもよい（画面の幅が変わったときは、もう一度呼ぶ）.
   */
  def keepInside(el: dom.HTMLElement): Unit = {
    val margin = 4.0
    el.style.width = ""
    el.style.transform = ""
    val (lo, hi) = Iterator.iterate(el.parentElement)(_.parentElement).takeWhile(_ != null)
      .filter(p => dom.window.getComputedStyle(p).overflowX != "visible")
      .map(_.getBoundingClientRect())
      .foldLeft((0.0, dom.document.documentElement.clientWidth.toDouble)) {
        case ((l, h), r) => (math.max(l, r.left), math.min(h, r.right))
      }
    val room = hi - lo - margin * 2
    if (room > 0 && el.getBoundingClientRect().width > room) el.style.width = s"${room}px"
    val r = el.getBoundingClientRect()
    val dx =
      if (r.left < lo + margin) lo + margin - r.left else if (r.right > hi - margin) hi - margin - r.right else 0.0
    if (dx != 0) el.style.transform = s"translateX(${dx}px)"
  }

  /** クリップボードに写し、お知らせを出す. */
  def copy(text: String, message: String = "コピーしました"): Unit = {
    dom.window.navigator.clipboard.writeText(text)
    if (message.nonEmpty) Toasts.show(message)
  }

  /** ファイルとして保存させる（Blob か URL）. */
  def download(blob: dom.Blob, fileName: String): Unit = {
    val url = dom.URL.createObjectURL(blob)
    downloadUrl(url, fileName)
    dom.window.setTimeout(() => dom.URL.revokeObjectURL(url), 1000)
  }

  def downloadUrl(url: String, fileName: String): Unit = {
    val a = dom.document.createElement("a").asInstanceOf[dom.HTMLAnchorElement]
    a.href = url
    a.setAttribute("download", fileName)
    a.style.display = "none"
    dom.document.body.appendChild(a)
    a.click()
    a.remove()
  }

  /** ファイルの選択の input から選んだファイルを取り出し、同じファイルを選び直せるよう空に戻す. */
  def takeFiles(e: dom.Event): List[dom.File] = {
    val input = e.target.asInstanceOf[dom.HTMLInputElement]
    val fs = Option(input.files).map(l => (0 until l.length).map(l(_)).toList).getOrElse(Nil)
    input.value = ""
    fs
  }

  /** ドロップしたファイル（dragover で preventDefault しておく）. */
  def droppedFiles(e: dom.DragEvent): List[dom.File] =
    Option(e.dataTransfer).flatMap(dt => Option(dt.files)).map(l => (0 until l.length).map(l(_)).toList).getOrElse(Nil)

}

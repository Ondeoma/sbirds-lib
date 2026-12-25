package sbirds.web

import org.scalajs.dom

import scala.scalajs.js

/** 本文のエディタ（templates/editor-base.js）の色. 文字の色と、表のセルの背景で同じ色を使う. */
object TextColors {

  /** 色名（保存する値）と表示名. 実際の色は editor-base.css で決める（ダークモード対応）. */
  val colors: List[(String, String)] = List(
    "gray" -> "グレー",
    "brown" -> "ブラウン",
    "orange" -> "オレンジ",
    "yellow" -> "イエロー",
    "green" -> "グリーン",
    "blue" -> "ブルー",
    "purple" -> "パープル",
    "pink" -> "ピンク",
    "red" -> "レッド"
  )

  /** 編集欄での文字の色のマーク（editor-base.js の textColor）. */
  val Mark = "textColor"

  /** 文字の色を付ける・外す（None）ときの、エディタの操作（TiptapHandle の run に渡す）. */
  def steps(color: Option[String]): js.Array[js.Array[js.Any]] = js.Array(
    color.fold(js.Array[js.Any]("unsetMark", Mark))(c =>
      js.Array[js.Any]("setMark", Mark, js.Dynamic.literal(color = c))
    )
  )

  /** 今の文字の色（attrs は、エディタの attrs(Mark) の戻り値）. */
  def of(attrs: js.Dynamic): Option[String] =
    Option(attrs.color).filterNot(js.isUndefined).map(_.toString).filter(c => colors.exists(_._1 == c))

  /**
   * ツールバーの「文字の色」のボタン. 押すと色の一覧を開き、選ぶと pick を呼ぶ（None は色を外す）.
   * 選択範囲が消えないように、エディタのフォーカスは外さない.
   */
  final class Button(current: () => Option[String], pick: Option[String] => Unit) {
    private var close: () => Unit = () => ()
    private val icon = dom.document.createElement("span").asInstanceOf[dom.HTMLElement]
    icon.className = "sk-color-icon"
    icon.textContent = "A"

    val el: dom.HTMLButtonElement = tool("文字の色")(toggle())
    el.setAttribute("aria-haspopup", "true")
    el.setAttribute("aria-expanded", "false")
    el.appendChild(icon)

    /** カーソルの位置の文字の色を、ボタンに出す. */
    def refresh(): Unit = paint(icon, current())

    private def paint(e: dom.HTMLElement, color: Option[String]): Unit =
      color.fold(e.removeAttribute("data-fg"))(e.setAttribute("data-fg", _))

    private def tool(title: String)(f: => Unit): dom.HTMLButtonElement = {
      val b = dom.document.createElement("button").asInstanceOf[dom.HTMLButtonElement]
      b.`type` = "button"
      b.className = "sk-tb"
      b.title = title
      b.setAttribute("aria-label", title)
      b.addEventListener("mousedown", (e: dom.Event) => e.preventDefault())
      b.addEventListener("click", (_: dom.Event) => f)
      b
    }

    private def toggle(): Unit = if (el.getAttribute("aria-expanded") == "true") close() else open()

    private def open(): Unit = {
      val box = dom.document.createElement("div").asInstanceOf[dom.HTMLElement]
      box.className = "sk-colors"
      val now = current()
      ((None, "色を付けない") :: colors.map((id, name) => (Some(id), name))).foreach { (id, name) =>
        val b = tool(name) { close(); pick(id) }
        b.textContent = if (id.isEmpty) "×" else "A"
        paint(b, id)
        b.classList.toggle("active", id == now)
        box.appendChild(b)
      }
      dom.document.body.appendChild(box)
      place(box)
      val outside: js.Function1[dom.Event, Unit] = e => {
        val t = e.target.asInstanceOf[dom.Node]
        if (!box.contains(t) && !el.contains(t)) close()
      }
      // 本文を打ち始めたら閉じる. Esc は、ダイアログの中でも一覧だけを閉じる
      val key: js.Function1[dom.KeyboardEvent, Unit] = e =>
        if (e.key == "Escape") { e.preventDefault(); e.stopPropagation(); close() }
        else if (!box.contains(e.target.asInstanceOf[dom.Node]) && !el.contains(e.target.asInstanceOf[dom.Node]))
          close()
      dom.window.addEventListener("mousedown", outside, true)
      dom.window.addEventListener("scroll", outside, true)
      dom.window.addEventListener("keydown", key, true)
      el.setAttribute("aria-expanded", "true")
      close = () => {
        box.remove()
        dom.window.removeEventListener("mousedown", outside, true)
        dom.window.removeEventListener("scroll", outside, true)
        dom.window.removeEventListener("keydown", key, true)
        el.setAttribute("aria-expanded", "false")
        close = () => ()
      }
    }

    /** ボタンのすぐ下に出す（下に入らなければ上. 画面の右にはみ出さない）. */
    private def place(box: dom.HTMLElement): Unit = {
      val r = el.getBoundingClientRect()
      val b = box.getBoundingClientRect()
      val up = r.bottom + 4 + b.height > dom.window.innerHeight && r.top - 4 - b.height > 0
      box.style.left =
        s"${math.max(4.0, math.min(r.left, dom.document.documentElement.clientWidth - b.width - 4))}px"
      box.style.top = s"${if (up) r.top - 4 - b.height else r.bottom + 4}px"
    }
  }
}

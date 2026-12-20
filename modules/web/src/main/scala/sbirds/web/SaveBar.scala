package sbirds.web

import org.scalajs.dom

import scala.scalajs.js

/**
 * 保存の帯（.savebar）と、⌘S・Ctrl+S での保存.
 *
 * 長いフォームでも、スクロールせずに保存できるようにする. 画面ごとに仕掛けを書かずに済むよう、文書全体で入力と送信を見張る.
 * 使い方: 起動のときに `SaveBar.install()` を 1 回呼び、フォームの中の保存のボタンを `<div class="savebar">` で囲む.
 * ダイアログ（.modal）の中のフォームは、保存のボタン列に `save-actions` を付ける（ダイアログの下に貼りつく）.
 *
 *   - 保存の帯を持つフォームに入力すると、フォームに dirty の印を付ける（帯に「未保存の変更があります」と出す）. 送ると印を外す.
 *   - ⌘S・Ctrl+S: 入力中の欄のフォームを、なければ開いているダイアログ・画面に見えている保存の帯のフォームを送る.
 *     ブラウザの「ページを保存」は出さない. 送るのは保存の帯（.savebar）か保存のボタン列（.save-actions）を持つフォームだけ
 *     （メールを送る・ログインするなどのフォームを、うっかり送らないため）.
 *   - 見た目は、サービスの CSS の変数（--surface・--line・--muted・--warn）で塗る. サービスの CSS で上書きできるよう、head の先頭に入れる.
 */
object SaveBar {

  private val css =
    """
/* 保存の帯: 画面の下に浮かべる. 左に未保存の印か、⌘S・Ctrl+S の案内を出す */
.savebar { position: sticky; bottom: .75rem; z-index: 30; display: flex; gap: .8rem; align-items: center; justify-content: flex-end; flex-wrap: wrap;
  margin: 1rem 0 1.2rem; padding: .6rem .7rem .6rem 1rem; border: 1px solid var(--line); border-radius: 12px;
  background: color-mix(in srgb, var(--surface) 90%, transparent); backdrop-filter: blur(10px); -webkit-backdrop-filter: blur(10px);
  box-shadow: 0 6px 24px rgba(15, 23, 42, .16); }
.savebar::before { content: "Ctrl+S でも保存できます"; margin-right: auto; font-size: .8rem; color: var(--muted); }
:root[data-mac] .savebar::before { content: "⌘S でも保存できます"; }
form.dirty .savebar { border-color: color-mix(in srgb, var(--warn) 55%, var(--line)); }
:root form.dirty .savebar::before { content: "● 未保存の変更があります"; color: var(--warn); font-weight: 600; }
.savebar > .error { margin: 0; }
.savebar button.primary { min-width: 6.5rem; }
.panel > .savebar { margin: 1rem -.4rem -.3rem; }
@media (max-width: 720px) {
  .savebar { bottom: .5rem; }
  /* スマホにはキーボードの案内は要らない（未保存の印だけ出す） */
  .savebar::before, :root[data-mac] .savebar::before { content: ""; }
  :root form.dirty .savebar::before { content: "● 未保存"; }
  .savebar button.primary { flex: 1; }
}
/* 保存の帯がある画面では、お知らせを帯の上に出す（保存のボタンを隠さない） */
body:has(.savebar) .toasts { bottom: 5rem; }
/* ダイアログの保存・閉じるのボタン列: 中身が長くても、ダイアログの下に貼りつける */
.modal .save-actions { position: sticky; bottom: 0; z-index: 5; margin: 1rem -1.4rem -1.2rem; padding: .8rem 1.4rem;
  background: var(--surface); border-top: 1px solid var(--line); border-radius: 0 0 14px 14px; }
@media (max-width: 720px) { .modal .save-actions { margin: 1rem -1rem -1rem; padding: .7rem 1rem; } }
"""

  private var installed = false

  private def formOf(t: dom.EventTarget): Option[dom.html.Form] = t match {
    case e: dom.Element => Option(e.closest("form")).map(_.asInstanceOf[dom.html.Form])
    case _ => None
  }

  private def hasBar(f: dom.html.Form): Boolean = f.querySelector(".savebar") != null

  private def savable(f: dom.html.Form): Boolean = f.querySelector(".savebar, .save-actions") != null

  /** 送るボタンが押せるフォームか（保存中で押せないときは送らない）. */
  private def submittable(f: dom.html.Form): Boolean = {
    val b = f.querySelectorAll("button[type=submit]")
    (0 until b.length).exists(i => !b(i).asInstanceOf[dom.html.Button].disabled)
  }

  private def visible(e: dom.Element): Boolean = e.getClientRects().length > 0

  private def all(sel: String): Seq[dom.Element] = {
    val l = dom.document.querySelectorAll(sel)
    (0 until l.length).map(l(_))
  }

  /** 仕組みとスタイルを入れる（起動のときに 1 回. 2 回目からは何もしない）. */
  def install(): Unit = if (!installed) {
    installed = true
    val style = dom.document.createElement("style")
    style.textContent = css
    dom.document.head.insertBefore(style, dom.document.head.firstChild)
    if (dom.window.navigator.userAgent.contains("Mac")) dom.document.documentElement.setAttribute("data-mac", "")

    val mark: js.Function1[dom.Event, Unit] = e => formOf(e.target).filter(hasBar).foreach(_.classList.add("dirty"))
    dom.document.addEventListener("input", mark, true)
    dom.document.addEventListener("change", mark, true)
    dom.document.addEventListener(
      "submit",
      (e: dom.Event) => formOf(e.target).foreach(_.classList.remove("dirty")),
      true
    )
    dom.document.addEventListener(
      "keydown",
      (e: dom.KeyboardEvent) =>
        if ((e.metaKey || e.ctrlKey) && !e.altKey && !e.shiftKey && e.key.toLowerCase == "s") {
          val focused = Option(dom.document.activeElement).flatMap(formOf).filter(f => savable(f) && submittable(f))
          // 開いているダイアログを、画面の保存の帯より先にする
          lazy val barForm = (all(".modal .save-actions") ++ all(".savebar")).filter(
            visible
          ).flatMap(formOf).find(submittable)
          focused.orElse(barForm).foreach { f =>
            e.preventDefault()
            f.asInstanceOf[js.Dynamic].requestSubmit()
          }
        }
    )
  }
}

package sbirds.web

import io.github.ondeoma.scalactive.reactive.*
import org.scalajs.dom

import scala.scalajs.js

/**
 * 最近使った絵文字（parts/EmojiPicker.st の「最近」のタブ）. 選んだ絵文字（カスタム絵文字は ":名前:"）を、新しい順に Max 個まで覚える.
 * この端末の localStorage に、ログインした人（Observe.setUser の ID）ごとに置く（サービスごとの origin なので、サービスでも分かれる）.
 * localStorage が使えないときは、開いているあいだだけ覚える.
 */
object RecentEmojis {

  val Max = 24

  val list: RV[List[String]] = RV(Nil)
  private var loadedFor: Option[String] = None

  private def key: String = "sbirds.recentEmojis." + Observe.userId.getOrElse("-")

  /** 今の利用者の分を読む（利用者が変われば読み直す）. */
  def load(): Unit = {
    val k = key
    if (!loadedFor.contains(k)) {
      loadedFor = Some(k)
      list :=
        scala.util.Try(Option(dom.window.localStorage.getItem(k))).toOption.flatten
          .flatMap(s => scala.util.Try(js.JSON.parse(s).asInstanceOf[js.Array[String]].toList).toOption)
          .getOrElse(Nil).filter(e => e.nonEmpty && e.length <= 40).take(Max)
    }
  }

  /** 使った絵文字を先頭に置く. */
  def use(e: String): Unit = if (e.nonEmpty) {
    load()
    list := (e :: list.v.filterNot(_ == e)).take(Max)
    scala.util.Try(dom.window.localStorage.setItem(key, js.JSON.stringify(js.Array(list.v*))))
  }

}

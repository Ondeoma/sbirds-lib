package sbirds.web

import io.circe.syntax.*
import io.github.ondeoma.scalactive.reactive.*
import org.scalajs.dom
import sbirds.shared.{RecentEmojiList, RecentEmojiReq}

import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js

/**
 * 最近使った絵文字（parts/EmojiPicker.st の「最近」のタブ）. 選んだ絵文字（カスタム絵文字は ":名前:"）を、新しい順に覚える（規則は RecentEmojiList）.
 * サーバー（/api/me/recent-emojis. 表は sbirds.db.RecentEmojiStore）に利用者ごとに覚え、端末をまたいで同じものを出す.
 * すぐ出せるよう、この端末の localStorage にも写しを置く（ログインした人（Observe.setUser の ID）ごと）.
 * サーバーに API が無い・つながらないときは、端末の分だけを使う.
 */
object RecentEmojis {

  val Max: Int = RecentEmojiList.Max

  val list: RV[List[String]] = RV(Nil)
  private var loadedFor: Option[String] = None

  private val Url = "/api/me/recent-emojis"

  private object Api extends ApiBase

  private def key: String = "sbirds.recentEmojis." + Observe.userId.getOrElse("-")

  /** 今の利用者の分を読む（利用者が変われば読み直す）. 端末の写しをすぐ出し、サーバーの分と合わせたものに置き換える. */
  def load(): Unit = {
    val k = key
    if (!loadedFor.contains(k)) {
      loadedFor = Some(k)
      val local = RecentEmojiList.clean(
        scala.util.Try(Option(dom.window.localStorage.getItem(k))).toOption.flatten
          .flatMap(s => scala.util.Try(js.JSON.parse(s).asInstanceOf[js.Array[String]].toList).toOption)
          .getOrElse(Nil)
      )
      list := local
      if (Observe.userId.isDefined) send(RecentEmojiReq(emojis = local))
    }
  }

  /** 使った絵文字を先頭に置く（サーバーにも送る）. */
  def use(e: String): Unit = if (RecentEmojiList.valid(e)) {
    load()
    set(RecentEmojiList.push(list.v, e))
    if (Observe.userId.isDefined) send(RecentEmojiReq(emoji = Some(e)))
  }

  private def send(r: RecentEmojiReq): Unit =
    Api.post[List[String]](Url, r.asJson.dropNullValues).foreach(set)

  private def set(l: List[String]): Unit = {
    list := l
    scala.util.Try(dom.window.localStorage.setItem(key, js.JSON.stringify(js.Array(l*))))
  }

}

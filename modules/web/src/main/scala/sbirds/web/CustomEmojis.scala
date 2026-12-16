package sbirds.web

import io.circe.{Decoder, Json}
import io.github.ondeoma.scalactive.components.ComponentManager.*
import org.scalajs.dom

import scala.concurrent.Future
import scala.scalajs.js
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue

/** カスタム絵文字（/api/emoji の 1 つ）. */
final case class CustomEmojiItem(name: String, url: String, createdBy: Option[String]) derives Decoder

/**
 * カスタム絵文字（/api/emoji から一度だけ読む. 登録・削除の後は force で読み直す）.
 * parts/EmojiPicker.st が使う. 画像は /api/emoji/{name}/image.
 * 本文に入れたものは ":name:" の文字で保存され、表示のときに renderIn（Rich.directive）が画像に置き換える.
 */
object CustomEmojis {

  val custom: RV[List[CustomEmojiItem]] = RV(Nil)
  private var loaded = false

  // 401 はログイン画面へ（ApiBase の既定のまま）
  private object Api extends ApiBase

  def load(force: Boolean = false): Unit = if (!loaded || force) {
    loaded = true
    Api.get[List[CustomEmojiItem]]("/api/emoji").foreach { list =>
      custom := list
      // 一覧が届く前に描いた本文も置き換える
      dom.document.querySelectorAll(".rich").foreach(renderIn)
    }
  }

  /** 登録する（name は半角の英小文字・数字・_ + - の 2〜32 文字）. */
  def add(name: String, file: dom.File): Future[Unit] =
    Api.postFile[Json](s"/api/emoji?name=${Api.enc(name)}", file, file.name).map(_ => ())

  def remove(name: String): Future[Unit] = Api.delete(s"/api/emoji/$name")

  /** ":name:" ならその名前. */
  def nameOf(e: String): Option[String] =
    Option(e).filter(_.matches("^:[a-z0-9_+-]{2,32}:$")).map(_.drop(1).dropRight(1))

  /** ":name:" ならカスタム絵文字の画像の URL. */
  def image(e: String): Option[String] = nameOf(e).map(n => s"/api/emoji/$n/image")

  private val InTextRe = js.RegExp(":([a-z0-9_+-]{2,32}):", "g")

  /**
   * root の中の文字の ":name:" のうち、登録してあるカスタム絵文字を画像にする（コード・リンク・入力欄の中は除く.
   * 登録していない名前や "12:30:45" のような文字はそのまま）. 描き直しのたびに呼んでよい（置き換えた所は文字でなくなる）.
   */
  def renderIn(root: dom.Element): Unit = {
    val names = custom.v.map(_.name).toSet
    if (names.nonEmpty) {
      val walker = dom.document.createTreeWalker(root, dom.NodeFilter.SHOW_TEXT, null, false)
      val targets = scala.collection.mutable.ListBuffer.empty[dom.Text]
      while (walker.nextNode() != null) {
        val t = walker.currentNode.asInstanceOf[dom.Text]
        t.parentNode match {
          case p: dom.Element if p.closest("code, pre, a, [contenteditable=true]") == null && t.data.contains(':') =>
            targets += t
          case _ =>
        }
      }
      targets.foreach { t =>
        val s = t.data
        InTextRe.lastIndex = 0
        val parts = scala.collection.mutable.ListBuffer.empty[dom.Node]
        var pos = 0
        var m = InTextRe.exec(s)
        while (m != null) {
          val name = m(1).getOrElse("")
          if (names.contains(name)) {
            if (m.index > pos) parts += dom.document.createTextNode(s.substring(pos, m.index))
            parts += emojiImage(name)
            pos = m.index + m(0).getOrElse("").length
          } else InTextRe.lastIndex = m.index + 1 // ":a:b:" の ":b:" も見る
          m = InTextRe.exec(s)
        }
        if (pos > 0) {
          if (pos < s.length) parts += dom.document.createTextNode(s.substring(pos))
          parts.foreach(n => t.parentNode.insertBefore(n, t))
          t.parentNode.removeChild(t)
        }
      }
    }
  }

  /** 文字の大きさに合わせた画像（CSP のため style 属性でなく CSSOM で付ける）. */
  private def emojiImage(name: String): dom.HTMLImageElement = {
    val img = dom.document.createElement("img").asInstanceOf[dom.HTMLImageElement]
    img.src = s"/api/emoji/$name/image"
    img.alt = s":$name:"
    img.title = s":$name:"
    img.className = "cemoji"
    img.style.height = "1.4em"
    img.style.width = "auto"
    img.style.verticalAlign = "-0.35em"
    img
  }

}

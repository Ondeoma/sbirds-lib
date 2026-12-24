package sbirds.web

import org.scalajs.dom

import scala.scalajs.js

/** 使っている端末の種類. */
object Platform {

  /** Mac か（iPhone・iPad を含む. userAgentData があればそれを、なければ platform・userAgent を見る. 分からなければ false）. */
  val apple: Boolean = scala.util.Try {
    val nav = dom.window.navigator.asInstanceOf[js.Dynamic]
    val p =
      Option(nav.userAgentData).filterNot(js.isUndefined).flatMap(d => Option(d.platform).filterNot(js.isUndefined))
        .map(_.toString).filter(_.nonEmpty)
        .orElse(Option(nav.platform).filterNot(js.isUndefined).map(_.toString))
        .getOrElse("") + " " + dom.window.navigator.userAgent
    p.contains("Mac") || p.contains("iPhone") || p.contains("iPad")
  }.getOrElse(false)

  /** パソコンの Mac か（iPad は Mac と名乗るので、タッチの数で除く）. */
  val mac: Boolean = apple && !dom.window.navigator.userAgent.contains("iPhone") &&
    scala.util.Try(dom.window.navigator.asInstanceOf[js.Dynamic].maxTouchPoints.asInstanceOf[Int]).getOrElse(0) == 0
}

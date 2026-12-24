package sbirds.web

import io.github.ondeoma.scalactive.components.ComponentManager.*
import io.github.ondeoma.scalactive.routes.Router
import org.scalajs.dom

/** 設定・管理の画面の左のメニュー（.side-nav）. 狭い画面では横に並べ、はみ出した分は横にずらして見る. */
object SideNav {

  /** 今の画面のメニュー（.router-link-active）が見えるように、横に並んだメニューをずらす. */
  def showActive(): Unit = dom.window.setTimeout(
    () =>
      Option(dom.document.querySelector(".side-nav .router-link-active")).foreach { a =>
        val el = a.asInstanceOf[dom.HTMLElement]
        Option(el.closest(".side-nav")).map(_.asInstanceOf[dom.HTMLElement]).filter(n => n.scrollWidth > n.clientWidth)
          .foreach(n => n.scrollLeft = el.offsetLeft - n.offsetLeft - (n.clientWidth - el.offsetWidth) / 2)
      },
    0
  )

  /** 今と、画面を移るたびに showActive を行う（コンポーネントの mounted で呼ぶ. 片付けられると止まる）. */
  inline def follow(): Unit = {
    showActive()
    watch(Router.href, false)((_, _) => showActive())
  }
}

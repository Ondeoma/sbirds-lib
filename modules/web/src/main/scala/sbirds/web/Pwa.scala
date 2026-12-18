package sbirds.web

import org.scalajs.dom

import scala.concurrent.Future
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js
import scala.scalajs.js.typedarray.Uint8Array

/**
 * PWA: Service Worker（frontend/public/sw.js）の登録と、プッシュ通知の購読（この端末で受け取る）.
 * 通知やリンクから開いたときは、開いている画面の中で切り替える（onOpen・launches. manifest の launch_handler は focus-existing）.
 * 設定の画面の部品 PushToggle から使う. sw.js は画面とは別に動くスクリプトなので JS のまま.
 */
object Pwa {

  private def nav: js.Dynamic = dom.window.navigator.asInstanceOf[js.Dynamic]
  // 無いブラウザもあるので window のプロパティとして読む（js.Dynamic.global だと ReferenceError になる）
  private def win: js.Dynamic = dom.window.asInstanceOf[js.Dynamic]
  private def supportsSw: Boolean = !js.isUndefined(nav.serviceWorker)
  private def supportsPush: Boolean =
    supportsSw && !js.isUndefined(win.PushManager) && !js.isUndefined(win.Notification)

  private def isLocalDev: Boolean = Set("localhost", "127.0.0.1").contains(dom.window.location.hostname)

  /**
   * 起動時に呼ぶ. 開発中（localhost）は localStorage の sw.dev=1 のときだけ（キャッシュで画面の変更が見えなくならないよう）.
   * 画面を閉じている間にプッシュ通知でアプリのアイコンに付いた印（sw.js）は、開いたら今の未読の数に合わせる（Badge）.
   */
  def register(): Unit = {
    Badge.sync()
    // 通知を押したとき（開き方が focus）に sw.js から届く: 読み込み直さずに、画面の中でそのページへ切り替えて答える
    if (supportsSw)
      nav.serviceWorker.addEventListener(
        "message",
        (e: dom.MessageEvent) => {
          val d = e.data.asInstanceOf[js.Dynamic]
          val kind = if (js.isUndefined(d) || d == null) "" else String.valueOf(d.selectDynamic("type"))
          if (kind == "sbirds-open") {
            val path = String.valueOf(d.url)
            if (open(path, "push"))
              e.asInstanceOf[js.Dynamic].ports.asInstanceOf[js.Array[dom.MessagePort]].headOption.foreach(_.postMessage(
                "ok"
              ))
          }
        }
      )
    launches()
    if (supportsSw && (!isLocalDev || scala.util.Try(dom.window.localStorage.getItem("sw.dev")).toOption.contains("1")))
      dom.window.addEventListener(
        "load",
        (_: dom.Event) => {
          nav.serviceWorker.register("/sw.js").asInstanceOf[js.Promise[js.Any]].toFuture.failed.foreach(_ => ())
        }
      )
  }

  /**
   * 外から開いたとき（プッシュ通知を押した・メールなどのリンクをインストールしたアプリが受け取った）に、画面を切り替える前に呼ぶもの.
   * 引数は開くパス（/… ）と、どこから開いたか（"push"・"link"）. 例: stui のタブ機能は、新しいタブで開く.
   */
  private val openers = js.Array[(String, String) => Unit]()

  def onOpen(f: (String, String) => Unit): Unit = openers.push(f)

  /** 同じサイトのパスなら、onOpen を呼んでから、画面の中でそのページへ切り替える（読み込み直さない）. */
  private def open(path: String, from: String): Boolean =
    if (!path.startsWith("/") || path.startsWith("//")) false
    else {
      openers.foreach(f => scala.util.Try(f(path, from)))
      io.github.ondeoma.scalactive.components.ComponentManager.Router.go(path)
      true
    }

  /**
   * インストールしたアプリ（PWA）で、メールなどのリンクを開いたとき: manifest の launch_handler（focus-existing）で、
   * 開いているアプリの画面に launchQueue で届く. 新しい画面を開かずに、その画面の中で切り替える.
   * 起動したときにも、今の場所で 1 回届くので、今の場所と同じなら何もしない.
   */
  private def launches(): Unit = {
    val q = win.launchQueue
    if (!js.isUndefined(q) && q != null)
      q.setConsumer((params: js.Dynamic) => {
        val target = params.targetURL
        if (!js.isUndefined(target) && target != null) {
          val u = new dom.URL(String.valueOf(target))
          val path = u.pathname + u.search + u.hash
          val here = dom.window.location.pathname + dom.window.location.search + dom.window.location.hash
          if (u.origin == dom.window.location.origin && path != here) open(path, "link")
        }
      })
  }

  private object PrefsApi extends ApiBase

  /** 通知をクリックしたときの開き方（"new" = 常に新しいタブ・"focus" = 開いている画面で切り替える. 個人設定. サーバーに保存）. */
  def openMode(): Future[String] =
    PrefsApi.get[io.circe.Json]("/api/push/prefs").map(_.hcursor.get[String]("open").getOrElse("new"))

  def setOpenMode(mode: String): Future[String] =
    PrefsApi.put[io.circe.Json]("/api/push/prefs", io.circe.Json.obj("open" -> io.circe.Json.fromString(mode)))
      .map(_.hcursor.get[String]("open").getOrElse(mode))

  private val isIos = js.RegExp("iPhone|iPad|iPod").test(dom.window.navigator.userAgent)
  private def standalone: Boolean =
    dom.window.matchMedia("(display-mode: standalone)").matches ||
      nav.standalone.asInstanceOf[js.UndefOr[Boolean]].contains(true)

  private def bytes(b64: String): Uint8Array = {
    val s = dom.window.atob(b64.replace('-', '+').replace('_', '/') + "=" * ((4 - b64.length % 4) % 4))
    val a = new Uint8Array(s.length)
    s.indices.foreach(i => a(i) = s.charAt(i).toShort)
    a
  }

  private def sameKey(sub: js.Dynamic, key: Uint8Array): Boolean = {
    val k = sub.options.applicationServerKey
    if (js.isUndefined(k) || k == null) true
    else {
      val a = new Uint8Array(k.asInstanceOf[scala.scalajs.js.typedarray.ArrayBuffer])
      a.length == key.length && (0 until a.length).forall(i => a(i) == key(i))
    }
  }

  private def subscription: Future[Option[js.Dynamic]] =
    nav.serviceWorker.getRegistration().asInstanceOf[js.Promise[js.UndefOr[js.Dynamic]]].toFuture.flatMap { reg =>
      reg.toOption match {
        case None => Future.successful(None)
        case Some(r) => r.pushManager.getSubscription().asInstanceOf[js.Promise[js.Dynamic]].toFuture.map(s =>
            Option(s).filterNot(js.isUndefined)
          )
      }
    }

  /** unsupported（使えない）・install（iPhone・iPad でホーム画面に追加すれば使える）・denied（ブラウザで拒否）・on・off. */
  def state(): Future[String] =
    if (!supportsPush) Future.successful(if (isIos && !standalone) "install" else "unsupported")
    else if (win.Notification.permission.toString == "denied") Future.successful("denied")
    else subscription.map(s => if (s.isDefined) "on" else "off")

  def enable(): Future[String] =
    win.Notification.requestPermission().asInstanceOf[js.Promise[String]].toFuture.flatMap { perm =>
      if (perm != "granted") state()
      else for {
        reg <- nav.serviceWorker.register("/sw.js").asInstanceOf[js.Promise[js.Dynamic]].toFuture
        _ <- nav.serviceWorker.ready.asInstanceOf[js.Promise[js.Any]].toFuture
        cfg <- Fetch.getJson("/api/push")
        key = bytes(cfg.hcursor.get[String]("publicKey").getOrElse(""))
        old <- reg.pushManager.getSubscription().asInstanceOf[js.Promise[js.Dynamic]].toFuture
        // サーバーの鍵が変わっていたら購読し直す
        kept <- if (old != null && !js.isUndefined(old) && !sameKey(old, key))
          old.unsubscribe().asInstanceOf[js.Promise[js.Any]].toFuture.map(_ => None)
        else Future.successful(Option(old).filterNot(js.isUndefined))
        sub <- kept.fold(reg.pushManager.subscribe(js.Dynamic.literal(
          userVisibleOnly = true,
          applicationServerKey = key
        )).asInstanceOf[js.Promise[js.Dynamic]].toFuture)(Future.successful)
        res <- dom.fetch(
          "/api/push/subscriptions",
          Fetch.init(dom.HttpMethod.POST, Some(js.JSON.stringify(sub.toJSON())))
        ).toFuture
        out <-
          if (res.ok) Future.successful("on")
          else
            res.text().toFuture.recover(_ => "").map { t =>
              // サーバーの文言（例: 端末の数の上限）があればそれを出す
              val msg = io.circe.parser.parse(t).toOption.flatMap(_.hcursor.get[String]("error").toOption)
              throw new Exception(msg.getOrElse("この端末を登録できませんでした"))
            }
      } yield out
    }

  /** ブラウザの通知の許可: default（まだ聞いていない）・granted・denied・unsupported（通知が無いブラウザ）. */
  def notificationPermission: String =
    if (js.isUndefined(win.Notification)) "unsupported" else win.Notification.permission.toString

  /**
   * 通知を許可してもらい、プッシュ通知も受け取るようにする（案内の部品 NotifyPrompt から使う）.
   * プッシュ通知が使えないブラウザでは、通知の許可だけを求める. 結果は state() と同じ値（プッシュ通知が無ければ許可の結果）.
   * ブラウザによっては、ボタンを押したときなどにしか許可を求められないので、利用者の操作から呼ぶ.
   */
  def allowNotifications(): Future[String] =
    if (supportsPush) enable()
    else if (notificationPermission == "default")
      win.Notification.requestPermission().asInstanceOf[js.Promise[String]].toFuture
    else Future.successful(notificationPermission)

  def disable(): Future[String] = subscription.flatMap {
    case None => Future.successful("off")
    case Some(sub) =>
      dom.fetch(
        "/api/push/subscriptions",
        Fetch.init(dom.HttpMethod.DELETE, Some(js.JSON.stringify(js.Dynamic.literal(endpoint = sub.endpoint))))
      ).toFuture.recover { case _ => null }
        .flatMap(_ => sub.unsubscribe().asInstanceOf[js.Promise[js.Any]].toFuture).map(_ => "off")
  }

}

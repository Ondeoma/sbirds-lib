<script lang="scala">
import sbirds.web.{LocalPrefs, Pwa, Toasts}

import scala.concurrent.Future
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue

// 通知を許可してもらう案内. 押すと、ブラウザの通知を許可してもらい、プッシュ通知（ブラウザを閉じていても届く）も受け取るようにする.
// 出すのは、まだ通知の許可を聞いていないときと、許可はあるがこの端末でプッシュ通知を受け取っていないとき.
// 「今はしない」を押すと、この端末では出さない（設定の画面の PushToggle からはいつでも変えられる）.
case class Props(prefs: LocalPrefs,
                 text: String = "新しいメッセージを通知で受け取れます。画面を開いていないときや、ブラウザを閉じているときもお知らせします。")

case class State(show: RV[Boolean] = RV(false), act: ActionState = useAction())

def initState() = State()

val DismissKey = "notify-prompt"

def mounted(props: Props, s: State): Unit =
  if (props.prefs.get(DismissKey, "") != "dismissed")
    (Pwa.notificationPermission match {
      case "default" => Future.successful(true)
      case "granted" => Pwa.state().map(_ == "off")
      case _         => Future.successful(false)
    }).foreach(s.show := _)

// 通知の許可は取れたが、プッシュ通知を登録できなかった（プッシュ通知の仕組みが無いブラウザなど）ときは、案内を閉じてお知らせする.
// 画面を開いているあいだの通知（デスクトップ通知）は使える
def allow(s: State): Unit =
  s.act.run(Pwa.allowNotifications().recover {
    case e if Pwa.notificationPermission == "granted" =>
      Toasts.show(
        "通知を許可しました。ただし、このブラウザではプッシュ通知（ブラウザを閉じているときの通知）を登録できませんでした" +
          Option(e.getMessage).filter(_.nonEmpty).fold("")(m => s"（$m）"),
        error = true
      )
      "granted"
  }).foreach(_ => s.show := false)

def later(props: Props, s: State): Unit = {
  props.prefs.set(DismissKey, "dismissed")
  s.show := false
}
</script>

<template>
  <div v-if="s.show" class="notify-prompt" role="status">
    <span class="notify-prompt-text">{{ props.text }}</span>
    <button type="button" class="primary small" :disabled="s.act.busy" @click="allow(s)">通知を許可する</button>
    <button type="button" class="ghost small" :disabled="s.act.busy" @click="later(props, s)">今はしない</button>
    <span v-if="s.act.failed" class="error small"> {{ s.act.errorMessage }}</span>
  </div>
</template>

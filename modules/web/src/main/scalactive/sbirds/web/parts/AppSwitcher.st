<script lang="scala">
import sbirds.web.{AppNames, Dom, Formats, Sso, SsoApp}
import org.scalajs.dom
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue

// ヘッダーに置く、アプリの切り替え（sruru のポータルと同じアプリの一覧. sruru の SSO でつながっているので、選ぶとそのままそのアプリに入れる）.
// sruru のアカウントを確かめられない（開発用のログインなど）ときと、ほかに開けるアプリが無いときは何も出さない.
// 見た目はこの部品で持つ.
// left なら一覧をボタンの左端にそろえて開く（ボタンが画面の左のほうにあるとき）. どちらでも、画面からはみ出す分はずらす.
case class Props(left: Boolean = false)

case class State(open: RV[Boolean] = RV(false), panel: ElementRef[dom.HTMLElement] = ElementRef())

def initState() = State()

def apps = Sso.apps
def shown = Sso.apps.mapC(as => Sso.portalUrl.isDefined && as.exists(_.slug != AppNames.slug))
def portal: String = Sso.portalUrl.getOrElse("")
def href(a: SsoApp): String = a.launchUrl.getOrElse("")
def tileClass(a: SsoApp): String = if (a.slug == AppNames.slug) "as-tile here" else "as-tile"
def hasIcon(a: SsoApp): Boolean = a.iconUrl.isDefined
def icon(a: SsoApp): String = a.iconUrl.getOrElse("")
def initial(a: SsoApp): String = Formats.initials(a.name)
def toggle(s: State): Unit = {
  if (!s.open.v) Sso.check()
  s.open := !s.open.v
  fit(s)
}
def fit(s: State): Unit = nextTick().foreach(_ => if (s.open.v) s.panel.foreach(Dom.keepInside))
def mounted(s: State): Unit = useEventListener[dom.Event](dom.window, "resize")(_ => fit(s))
def key(s: State, e: dom.Event): Unit =
  if (e.asInstanceOf[dom.KeyboardEvent].key == "Escape") s.open := false
</script>

<template>
  <div v-if="shown.v" class="app-switcher" @keydown="key(s, event)">
    <button type="button" class="as-btn" title="アプリを切り替える" aria-label="アプリを切り替える" @click="toggle(s)">
      <svg viewBox="0 0 24 24" width="20" height="20" aria-hidden="true"><g fill="currentColor">
        <circle cx="5" cy="5" r="2"/><circle cx="12" cy="5" r="2"/><circle cx="19" cy="5" r="2"/>
        <circle cx="5" cy="12" r="2"/><circle cx="12" cy="12" r="2"/><circle cx="19" cy="12" r="2"/>
        <circle cx="5" cy="19" r="2"/><circle cx="12" cy="19" r="2"/><circle cx="19" cy="19" r="2"/></g></svg>
    </button>
    <div v-if="s.open" class="as-back" @click="s.open := false"></div>
    <div v-if="s.open" ref="s.panel" :class='if (props.left) "as-panel left" else "as-panel"'>
      <div class="as-grid">
        <a v-for="a in apps" :key="a.slug" :href="href(a)" :class="tileClass(a)" :title="a.name">
          <span class="as-icon"><img v-if="hasIcon(a)" :src="icon(a)" alt=""><template v-else>{{ initial(a) }}</template></span>
          <span class="as-name">{{ a.name }}</span>
        </a>
      </div>
      <a :href="portal" class="as-portal">ポータルを開く</a>
    </div>
  </div>
</template>

<style scoped>
.app-switcher { position: relative; display: inline-flex; }
.as-btn { display: inline-flex; align-items: center; justify-content: center; width: 34px; height: 34px; padding: 0; border: none; border-radius: 8px;
  background: none; color: var(--muted); cursor: pointer; }
.as-btn:hover { background: var(--hover); color: var(--fg); }
.as-back { position: fixed; inset: 0; z-index: 90; }
.as-panel { position: absolute; right: 0; top: calc(100% + 6px); z-index: 91; width: 320px; max-width: calc(100vw - 16px); max-height: 70vh; overflow-y: auto;
  background: var(--card, var(--bg)); border: 1px solid var(--line); border-radius: 12px; box-shadow: var(--shadow, 0 4px 16px rgba(0,0,0,.15)); padding: .6rem; }
.as-panel.left { right: auto; left: 0; }
.as-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: .25rem; }
.as-tile { display: flex; flex-direction: column; align-items: center; gap: .3rem; padding: .55rem .25rem; border-radius: 10px; color: var(--fg);
  text-decoration: none; text-align: center; }
.as-tile:hover { background: var(--hover); text-decoration: none; }
.as-tile.here { background: var(--hover); }
.as-icon { display: inline-flex; align-items: center; justify-content: center; width: 40px; height: 40px; border-radius: 10px; overflow: hidden;
  background: var(--line); font-weight: 600; font-size: .9rem; }
.as-icon img { width: 100%; height: 100%; object-fit: contain; display: block; }
.as-name { font-size: .75rem; line-height: 1.3; max-width: 100%; overflow: hidden; text-overflow: ellipsis; display: -webkit-box; -webkit-line-clamp: 2;
  -webkit-box-orient: vertical; word-break: break-word; }
.as-portal { display: block; text-align: center; margin-top: .4rem; padding: .45rem; border-top: 1px solid var(--line); font-size: .8rem; color: var(--accent); }
</style>

<script lang="scala">
import sbirds.web.{Formats, Sso, SsoAccount}

// ヘッダーのユーザーのメニューに置く、アカウントの切り替え（sruru でこのブラウザがログインしているほかのアカウント）と追加.
// 選ぶと、そのアカウントでこのサービスに入り直す（sruru でもそのアカウントが使用中になる）.
// sruru のアカウントを確かめられない（開発用のログインなど）ときは何も出さない.
// 見た目はこの部品で持つ（サービスの style.css に .avatar の定義が無いこともあるため）.
def others = Sso.others
def enabled = Sso.enabled
def email(a: SsoAccount): String = a.email.getOrElse("")
def initial(a: SsoAccount): String = Formats.initials(a.name)
def picture(a: SsoAccount): String = a.avatarUrl.getOrElse("")
def hasPicture(a: SsoAccount): Boolean = a.avatarUrl.isDefined
// 画像が無いときの色（Avatar と同じ決め方）
def color(a: SsoAccount): String = {
  val h = scala.util.Try(java.util.UUID.fromString(a.sub).hashCode).getOrElse(a.sub.hashCode)
  s"background: hsl(${math.abs(h) % 360} 55% 48%)"
}
</script>

<template>
  <div v-if="enabled.v" class="account-switcher">
    <div v-if="others.v.nonEmpty" class="sso-label">アカウントを切り替え</div>
    <a v-for="a in others" :key="a.sub" href="#" class="sso-item sso-account" @click.prevent="Sso.switchTo(a.sub)">
      <span class="sso-avatar" :style="color(a)"><img v-if="hasPicture(a)" :src="picture(a)" alt="" referrerpolicy="no-referrer"><template v-else>{{ initial(a) }}</template></span>
      <span class="sso-who"><span class="sso-name">{{ a.name }}</span><span class="sso-email">{{ email(a) }}</span></span>
    </a>
    <a href="#" class="sso-item" @click.prevent="Sso.addAccount()">別のアカウントを使う</a>
  </div>
</template>

<style scoped>
.account-switcher { display: flex; flex-direction: column; border-top: 1px solid var(--line); border-bottom: 1px solid var(--line); margin: .25rem 0; padding: .25rem 0; }
.sso-label { padding: .2rem .7rem; font-size: .75rem; color: var(--muted); }
.sso-item { display: flex; align-items: center; gap: .5rem; padding: .45rem .7rem; border-radius: 6px; color: var(--fg); text-decoration: none; white-space: nowrap; }
.sso-item:hover { background: var(--hover); text-decoration: none; }
.sso-avatar { display: inline-flex; align-items: center; justify-content: center; flex: none; width: 24px; height: 24px; border-radius: 50%; overflow: hidden; color: #fff; font-size: 11px; font-weight: 600; }
.sso-avatar img { width: 100%; height: 100%; object-fit: cover; display: block; }
.sso-who { display: flex; flex-direction: column; min-width: 0; line-height: 1.25; }
.sso-name, .sso-email { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sso-email { font-size: .75rem; color: var(--muted); }
</style>

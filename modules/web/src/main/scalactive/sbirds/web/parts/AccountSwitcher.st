<script lang="scala">
import sbirds.web.{Sso, SsoAccount}

// ヘッダーのユーザーのメニューに置く、アカウントの切り替え（sruru でこのブラウザがログインしているほかのアカウント）と追加.
// 選ぶと、そのアカウントでこのサービスに入り直す（sruru でもそのアカウントが使用中になる）.
// sruru のアカウントを確かめられない（開発用のログインなど）ときは何も出さない.
def others = Sso.others
def enabled = Sso.enabled
def email(a: SsoAccount): String = a.email.getOrElse("")
</script>

<template>
  <div v-if="enabled.v" class="account-switcher">
    <div v-if="others.v.nonEmpty" class="sso-label muted small">アカウントを切り替え</div>
    <a v-for="a in others" :key="a.sub" href="#" class="sso-account" @click.prevent="Sso.switchTo(a.sub)">
      <Avatar :user="Some(a.person)" :size="24" />
      <span class="sso-who"><span>{{ a.name }}</span><span class="muted small">{{ email(a) }}</span></span>
    </a>
    <a href="#" class="sso-add" @click.prevent="Sso.addAccount()">別のアカウントを使う</a>
  </div>
</template>

<style scoped>
.account-switcher { display: flex; flex-direction: column; border-top: 1px solid var(--line); border-bottom: 1px solid var(--line); margin: .25rem 0; padding: .25rem 0; }
.sso-label { padding: .2rem .75rem; }
.sso-account { display: flex; align-items: center; gap: .5rem; }
.sso-who { display: flex; flex-direction: column; min-width: 0; line-height: 1.25; }
.sso-who span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
</style>

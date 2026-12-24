<script lang="scala">
import org.scalajs.dom
import sbirds.web.{AppNames, DevLogin}

import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue

// ログインの画面. 本番は IdP（OIDC）へ、開発用（dev. DEV_LOGIN=true で IdP の設定が無いとき）は名前を入れるだけでログインする.
// admin: 「管理者としてログイン」の最初の値（None なら出さない）、groups: グループの欄に出す例（空なら欄を出さない）、
// emailNote: メールアドレスの欄の補足.
case class Props(dev: Boolean = true,
                 oidc: Boolean = false,
                 admin: Option[Boolean] = Some(true),
                 groups: String = "",
                 emailNote: String = "任意")

case class State(name: RV[String] = RV(""), email: RV[String] = RV(""), admin: RV[Boolean], groups: RV[String] = RV(""), act: ActionState = useAction())

def initState(props: Props) = State(admin = RV(props.admin.getOrElse(false)))

def groups(s: State, props: Props): Option[List[String]] =
  Option.when(props.groups.nonEmpty)(s.groups.v.split(',').map(_.trim).filter(_.nonEmpty).toList)

def login(s: State, props: Props): Unit =
  s.act.run(DevLogin.login(s.name.v.trim, s.email.v.trim, props.admin.map(_ => s.admin.v), groups(s, props)))
    .foreach(to => dom.window.location.href = to)
</script>

<template>
  <div class="page narrow">
    <div class="card login">
      <img :src='AppNames.logo("/logo.svg").v' alt="" height="88" class="logo brand-logo">
      <h1>{{ AppNames.self }}<template v-if="!props.oidc"> にログイン</template></h1>
      <p v-if="DevLogin.loggedOut" class="ok">ログアウトしました。</p>
      <template v-if="props.oidc">
        <p class="muted">組織のアカウント（OpenID Connect）でログインします。</p>
        <a class="btn primary big" :href="DevLogin.oidcUrl">ログイン</a>
      </template>
      <form v-if="props.dev" @submit.prevent="login(s, props)">
        <p class="muted small">開発用のログインです（IdP が設定されていない環境だけで使えます）。</p>
        <label class="field"><span>名前</span><input type="text" v-model="s.name" placeholder="山田 太郎" v-focus data-testid="dev-login-name"></label>
        <label class="field"><span>メールアドレス（{{ props.emailNote }}）</span><input type="email" v-model="s.email"></label>
        <label v-if="props.groups.nonEmpty" class="field"><span>グループ（任意。カンマ区切り。グループでの共有・権限を試すとき）</span><input type="text" v-model="s.groups" :placeholder="props.groups"></label>
        <label v-if="props.admin.isDefined" class="check small"><input type="checkbox" v-model="s.admin"> 管理者としてログイン</label>
        <p v-if="s.act.failed" class="error">{{ s.act.errorMessage }}</p>
        <p><button type="submit" class="primary" :disabled="s.act.busy">ログイン</button></p>
      </form>
    </div>
  </div>
</template>

<style scoped>
.login { max-width: 420px; margin: 8vh auto 0; padding: 1.8rem; text-align: center; border: 1px solid var(--line); border-radius: 10px; }
.field { display: flex; flex-direction: column; gap: .25rem; margin: .8rem 0; }
.login form { text-align: left; }
.logo { display: block; margin: 0 auto .4rem; width: auto; max-width: 240px; }
.big { font-size: 1rem; padding: .6rem 2.4rem; border-radius: 999px; }
.check { display: flex; align-items: center; gap: .4rem; margin: .8rem 0; }
</style>

<script lang="scala">
import sbirds.web.{ApiKeyInfo, Dates, Dialog, LeaveGuard, Toasts}
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue

// スコープを選べる API キーの一覧・発行・失効（個人設定の自分のキー・管理の画面のサービスアカウントのキー）.
// 読み書きだけを選ぶ API トークン（/api/tokens）は ApiTokenSettings.
// base は一覧と発行の URL（失効は base/{id}）、owner は文言に出す持ち主（「あなた」・サービスアカウントの名前）、
// scopes は（スコープ, 説明）の一覧、samples は発行したキーから作る使い方の例（説明, 写す文字列）.
// noExpiry が false なら無期限を選べない、note は発行の欄の下の注意.
case class Props(base: String,
                 owner: String,
                 scopes: List[(String, String)],
                 samples: String => List[(String, String)] = _ => Nil,
                 placeholder: String = "用途（例: 手元のスクリプト）",
                 noExpiry: Boolean = true,
                 note: String = "")

case class State(keys: RV[List[ApiKeyInfo]] = RV(Nil),
                 keyName: RV[String] = RV(""),
                 scopes: RV[List[String]] = RV(List("read")),
                 days: RV[String] = RV("90"),
                 created: RV[Option[String]] = RV(None),
                 create: ActionState = useAction())

def initState(props: Props) = State()

def mounted(s: State, props: Props): Unit = {
  load(s, props)
  LeaveGuard.install(() => s.created.v.isDefined, "発行した APIキーを、まだ控えていないかもしれません。この画面を離れると二度と表示できません。移りますか？", "移る")
}

def load(s: State, props: Props): Unit = Toasts.report(ApiKeyInfo.list(props.base))(s.keys := _)

def canCreate(s: State) = computed(s.keyName.v.trim.nonEmpty && s.scopes.v.nonEmpty && !s.create.busy.v)

def createKey(s: State, props: Props): Unit = if (canCreate(s).v)
  s.create.run(ApiKeyInfo.create(props.base, s.keyName.v.trim, s.scopes.v, s.days.v.toIntOption)).foreach { key =>
    s.created := Some(key); s.keyName := ""; s.scopes := List("read"); load(s, props)
  }

def revoke(s: State, props: Props, k: ApiKeyInfo): Unit =
  Dialog.confirm(s"APIキー「${k.name}」を失効させますか？使っているプログラムは使えなくなります。", "失効させる") {
    Toasts.report(ApiKeyInfo.revoke(props.base, k.id)) { _ => Toasts.show(s"「${k.name}」を失効させました"); load(s, props) }
  }

def onceRows(s: State, props: Props) =
  s.created.mapC(_.fold(List.empty[(String, String)])(k => ("APIキー" -> k) :: props.samples(k)))

def scopeLabel(props: Props, sc: String): String = props.scopes.collectFirst { case (`sc`, l) => l }.getOrElse(sc)
</script>

<template>
  <div>
    <form @submit.prevent="createKey(s, props)">
      <div class="row">
        <input type="text" v-model="s.keyName" :placeholder="props.placeholder" maxlength="100" class="grow" :aria-label='s"${props.owner}の APIキーの用途"'>
        <select v-model="s.days" aria-label="有効期限"><option value="30">30日</option><option value="90">90日</option><option value="365">1年</option><option v-if="props.noExpiry" value="">無期限</option></select>
      </div>
      <div class="row scopes">
        <span class="small muted">スコープ:</span>
        <label v-for="x in props.scopes" :key="x._1" class="small"><input type="checkbox" :value="x._1" v-model="s.scopes"> {{ x._2 }}（{{ x._1 }}）</label>
      </div>
      <p v-if="s.scopes.mapC(_.isEmpty)" class="error small">スコープを1つ以上選んでください</p>
      <p v-if='s.days.v == ""' class="warn small">無期限のキーは、漏れたときに気づきにくくなります。できるだけ期限を付けてください。</p>
      <p v-if="props.note.nonEmpty" class="muted small">{{ props.note }}</p>
      <p v-if="s.create.failed" class="error">{{ s.create.errorMessage }}</p>
      <button type="submit" class="primary" :disabled="!canCreate(s).v">発行</button>
    </form>
    <OnceBox v-if="s.created.mapC(_.isDefined)" message="APIキーを発行しました。" :rows="onceRows(s, props).v" note="安全な場所（パスワードの管理ツールなど）に保存してください。" :onClose="_ => s.created := None" />
    <div class="table-wrap keys">
      <table class="list">
        <thead><tr><th>用途</th><th class="hide-sp">キー</th><th>スコープ</th><th>有効期限</th><th>最終使用</th><th></th></tr></thead>
        <tbody>
          <tr v-for="k in s.keys" :key="k.id">
            <td>{{ k.name }}<div class="muted small">{{ Dates.ago(k.createdAt) }}</div></td>
            <td class="hide-sp"><code>{{ k.prefix }}…</code></td>
            <td class="small">{{ k.scopes.map(scopeLabel(props, _)).mkString("・") }}</td>
            <td class="small nowrap"><span :class="ApiKeyInfo.expiry(k.expiresAt)._2">{{ ApiKeyInfo.expiry(k.expiresAt)._1 }}</span></td>
            <td class="small nowrap">{{ k.lastUsedAt.map(Dates.ago).getOrElse("未使用") }}</td>
            <td><button class="danger small" @click="revoke(s, props, k)">失効</button></td>
          </tr>
          <tr v-if="s.keys.mapC(_.isEmpty)"><td colspan="6" class="muted">発行済みの APIキーはありません</td></tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<style scoped>
.scopes { margin: .5rem 0; flex-wrap: wrap; }
.keys { margin-top: 1rem; }
.keys td:first-child { min-width: 8rem; }
.warn { color: var(--warn); }
</style>

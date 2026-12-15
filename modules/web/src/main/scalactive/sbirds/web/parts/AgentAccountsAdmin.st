<script lang="scala">
import sbirds.shared.{AgentAccountDto, AgentKeyDto, Timestamp, UpdateAgentReq}
import sbirds.web.{AgentAccountsApi, Dialog, Dom, Toasts}
import org.scalajs.dom

import scala.scalajs.js

// 管理画面の「エージェント」: エージェント専用アカウント（skakapo などの AI エージェントが使う、ログインしないアカウント）の
// 作成・名前の変更・止める・キーの発行と失効（/api/admin/agents）. キーはいつも参照のみ.
// service: サービスの名前（MCP の設定の例に出す）、reads: 専用アカウントで読めるもの（「〜を読めます」に続く文）、
// note: 権限についての補足（見えないものがあるなど）、maxDays: キーの期限の上限（日. 期限なしを許さないサービスは Some）.
case class Props(service: String, reads: String, note: String = "", maxDays: Option[Int] = None)

case class State(agents: RV[List[AgentAccountDto]] = RV(Nil), name: RV[String] = RV(""),
                 keyName: RV[String] = RV("skakapo"), days: RV[String] = RV("90"),
                 created: RV[Option[(String, String)]] = RV(None))

def initState() = State()

def mounted(s: State): Unit = load(s)

def load(s: State): Unit = Toasts.report(AgentAccountsApi.list())(as => s.agents := as)

def create(s: State): Unit = {
  val name = s.name.v.trim
  if (name.isEmpty) Toasts.show("名前を入れてください", error = true)
  else Toasts.report(AgentAccountsApi.create(name)) { _ => s.name := ""; load(s) }
}

def rename(s: State, a: AgentAccountDto): Unit =
  Dialog.prompt("新しい名前", a.name, "変更") { n =>
    Toasts.report(AgentAccountsApi.update(a.id, UpdateAgentReq(name = Some(n))))(_ => load(s))
  }

def toggle(s: State, a: AgentAccountDto): Unit =
  if (a.disabled) Toasts.report(AgentAccountsApi.update(a.id, UpdateAgentReq(disabled = Some(false))))(_ => load(s))
  else Dialog.confirm(s"「${a.name}」を止めますか？（キーは使えなくなります。戻すとまた使えます）", "止める") {
    Toasts.report(AgentAccountsApi.update(a.id, UpdateAgentReq(disabled = Some(true))))(_ => load(s))
  }

def issue(s: State, a: AgentAccountDto): Unit = {
  val name = s.keyName.v.trim
  if (name.isEmpty) Toasts.show("キーの名前を入れてください", error = true)
  else Toasts.report(AgentAccountsApi.issueKey(a.id, name, s.days.v.toIntOption)) { c =>
    s.created := Some(a.id.toString -> c.key)
    load(s)
  }
}

def revoke(s: State, a: AgentAccountDto, k: AgentKeyDto): Unit =
  Dialog.confirm(s"「${a.name}」のキー「${k.name}」を失効させますか？（このキーを使っているエージェントは使えなくなります）", "失効") {
    Toasts.report(AgentAccountsApi.revokeKey(a.id, k.id))(_ => load(s))
  }

def when(t: Timestamp): String =
  t.toDate.asInstanceOf[js.Dynamic].toLocaleString("ja-JP", js.Dynamic.literal(dateStyle = "medium", timeStyle = "short")).asInstanceOf[String]
def expired(k: AgentKeyDto): Boolean = k.expiresAt.exists(_.toEpochMilli < js.Date.now())
def info(k: AgentKeyDto): String = List(
  "参照のみ",
  s"作成 ${when(k.createdAt)}",
  k.expiresAt.fold("期限なし")(e => (if (expired(k)) "期限切れ " else "期限 ") + when(e)),
  k.lastUsedAt.fold("未使用")(u => s"最後に使用 ${when(u)}")
).mkString("・")

def createdFor(s: State, a: AgentAccountDto) = s.created.mapC(_.exists(_._1 == a.id.toString))
def createdText(s: State) = s.created.mapC(_.fold("")(_._2))
def noAgents(s: State) = s.agents.mapC(_.isEmpty)
def mcpUrl: String = dom.window.location.origin + "/mcp"
def toggleCls(a: AgentAccountDto): String = if (a.disabled) "small" else "small danger"
def toggleText(a: AgentAccountDto): String = if (a.disabled) "戻す" else "止める"
def hasNote(props: Props): Boolean = props.note.nonEmpty

def periods(props: Props): List[(String, String)] =
  List("30" -> "30日", "90" -> "90日", "365" -> "1年").filter(p => props.maxDays.forall(p._1.toInt <= _)) ++
    (if (props.maxDays.isEmpty) List("" -> "期限なし") else Nil)
</script>

<template>
  <section class="panel">
    <h2>エージェント</h2>
    <p class="small">エージェント専用アカウントは、skakapo などの AI エージェントが MCP で{{ props.reads }}を読むためのアカウントです。
      ログインはできず、キーはいつも参照のみです（変更するツールは使えず、一覧にも出ません）。
      キーは発行したときに一度だけ表示します。エージェントの設定に MCP の URL <code>{{ mcpUrl }}</code> とキーを登録してください。</p>
    <p v-if="hasNote(props)" class="small muted">{{ props.note }}</p>
    <form class="row new" @submit.prevent="create(s)">
      <input type="text" class="grow" v-model="s.name" maxlength="60" placeholder="名前（例: skakapo）">
      <button type="submit" class="primary">作成</button>
    </form>
    <div v-for="a in s.agents" :key="a.id" class="agent">
      <div class="row head">
        <b class="grow">{{ a.name }} <span v-if="a.disabled" class="muted small">（止めています）</span></b>
        <button class="small" @click="rename(s, a)">名前を変える</button>
        <button :class="toggleCls(a)" @click="toggle(s, a)">{{ toggleText(a) }}</button>
      </div>
      <div v-for="k in a.keys" :key="k.id" class="token">
        <div class="grow">
          <div>{{ k.name }} <code class="muted">{{ k.prefix }}…</code></div>
          <div class="muted small">{{ info(k) }}</div>
        </div>
        <button class="danger small" @click="revoke(s, a, k)">失効</button>
      </div>
      <form v-if="!a.disabled" class="row new" @submit.prevent="issue(s, a)">
        <input type="text" class="grow" v-model="s.keyName" maxlength="100" placeholder="キーの名前">
        <select v-model="s.days"><option v-for="x in periods(props)" :value="x._1">{{ x._2 }}</option></select>
        <button type="submit">キーを発行</button>
      </form>
      <div v-if="createdFor(s, a)" class="created">
        <p class="small"><b>キーを発行しました。</b>この値は今しか表示されません。{{ props.service }} の MCP のキーとしてエージェントに登録してください。</p>
        <div class="row">
          <input type="text" class="grow mono" readonly :value="createdText(s)">
          <button @click='Dom.copy(createdText(s).v, "キーをコピーしました")'>コピー</button>
          <button class="ghost" @click="s.created := None">閉じる</button>
        </div>
      </div>
    </div>
    <p v-if="noAgents(s)" class="muted small">エージェント専用アカウントはまだありません。</p>
  </section>
</template>

<style scoped>
.new { flex-wrap: wrap; gap: .4rem; margin: .6rem 0; }
.new input { min-width: 12rem; }
.agent { border-top: 1px solid var(--line); padding: .6rem 0; }
.head { gap: .4rem; align-items: center; }
.created { border: 1px solid var(--accent); border-radius: 8px; padding: .6rem .8rem; margin: .4rem 0; }
.created p { margin: 0 0 .4rem; }
.mono, code { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
.token { display: flex; align-items: center; gap: .6rem; padding: .4rem 0 .4rem 1rem; }
</style>

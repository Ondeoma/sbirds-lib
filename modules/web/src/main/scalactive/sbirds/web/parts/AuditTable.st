<script lang="scala">
import sbirds.web.{AuditRow, Dates}

// 監査ログの表. 操作の種類（kinds. "secret" -> "シークレット" など. 記録にあるものだけ出す）で絞り込める
case class Props(rows: List[AuditRow], kinds: List[(String, String)], loaded: Boolean = true)

case class State(kind: RV[String] = RV(""))

def initState(props: Props) = State()

def choices(props: Props): List[(String, String)] =
  ("" -> "すべての操作") :: props.kinds.filter((k, _) => props.rows.exists(_.kind == k))

def shown(s: State, props: Props) = s.kind.mapC(k => props.rows.filter(a => k.isEmpty || a.kind == k))
</script>

<template>
  <div>
    <div class="row tools">
      <select v-model="s.kind" aria-label="操作の種類で絞り込み"><option v-for="k in choices(props)" :value="k._1">{{ k._2 }}</option></select>
      <span class="muted small">{{ shown(s, props).v.size }} 件</span>
    </div>
    <div class="table-wrap">
      <table class="list">
        <thead><tr><th>日時</th><th>操作者</th><th>経路</th><th>操作</th><th>対象</th><th>詳細</th></tr></thead>
        <tbody>
          <tr v-for="a in shown(s, props)" :key="a.id">
            <td class="small nowrap" :title="Dates.dateTime(a.at)">{{ Dates.ago(a.at) }}</td>
            <td class="small">{{ a.actor }}</td>
            <td class="small nowrap">{{ a.via }}</td>
            <td class="nowrap"><span :class='if (a.danger) "badge danger" else "badge"' :title="a.action">{{ a.label }}</span></td>
            <td class="small target"><code v-if="a.target.nonEmpty">{{ a.target }}</code></td>
            <td class="small muted detail">{{ a.detail }}</td>
          </tr>
          <tr v-if="props.loaded && shown(s, props).v.isEmpty"><td colspan="6" class="muted">記録はありません</td></tr>
          <tr v-if="!props.loaded"><td colspan="6" class="muted">読み込み中…</td></tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<style scoped>
.tools { margin-bottom: .5rem; gap: .6rem; }
td:nth-child(2) { min-width: 6rem; }
td:nth-child(6) { min-width: 9rem; }
.target { word-break: break-all; max-width: 18rem; }
.detail { word-break: break-all; max-width: 22rem; }
</style>

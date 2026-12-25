<script lang="scala">
import sbirds.shared.{TimeFormat, Timestamp}
import sbirds.web.Times

import scala.scalajs.js

// 日時の表示の個人設定（「3分前」のように書くか・形式. この端末に記憶する）. 設定の画面の「画面の色」の近くに置く.
def sample: Timestamp = Timestamp(new js.Date().toISOString())
</script>

<template>
  <div class="time-settings">
    <div class="field"><span>日時の表示（この端末に記憶します）</span>
      <label class="rel"><input type="checkbox" :checked="Times.relative.v" @change="Times.setRelative(event.checked)"> 「たった今」「3分前」のように、どれだけ前かで表示する</label></div>
    <label class="field"><span>日時で表示するときの形式</span>
      <select :value="Times.format" @change="Times.setFormat(event.value)"><option v-for="f in TimeFormat.forLists" :value="f">{{ Times.renderFull(sample, f) }}</option></select></label>
  </div>
</template>

<style scoped>
.time-settings { margin: .6rem 0; }
.rel { display: flex; align-items: center; gap: .4rem; margin: 0; }
.rel input { width: auto; flex: none; margin: 0; }
</style>

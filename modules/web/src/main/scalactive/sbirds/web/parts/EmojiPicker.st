<script lang="scala">
import sbirds.web.{CustomEmojiItem, CustomEmojis, Dialog, Dom, EmojiSearch, RecentEmojis, Toasts}
import org.scalajs.dom

// リアクションの絵文字を選ぶ（分類ごと・カスタム絵文字）. カスタム絵文字はここで登録できる（/api/emoji）.
// 上の欄で、日本語・英語の名前で探せる（EmojiSearch. カスタム絵文字は登録した名前で）.
// 選んだものは「最近」のタブに出る（RecentEmojis. この端末に、人ごとに覚える）.
// categories は（分類の名前, 絵文字）. down なら下に、right なら右にそろえて開く.
case class Props(onPick: String => Unit,
                 onClose: Unit => Unit,
                 categories: List[(String, List[String])],
                 down: Boolean = false,
                 right: Boolean = false)

case class State(act: ActionState, tab: RV[String], q: RV[String] = RV(""), adding: RV[Boolean] = RV(false), name: RV[String] = RV(""),
                 input: ElementRef[dom.HTMLInputElement] = ElementRef(), root: ElementRef[dom.HTMLElement] = ElementRef())

// 最初は「最近」（使ったものがあれば）か、1 つ目の分類を開く
def initState(props: Props) = {
  RecentEmojis.load()
  State(useAction(), RV(if (RecentEmojis.list.v.nonEmpty) Recent else props.categories.headOption.map(_._1).getOrElse(Custom)))
}

def mounted(s: State): Unit = {
  CustomEmojis.load()
  s.root.foreach(fit)
  s.input.foreach(_.focus())
}

/** 画面と、はみ出しを隠す親（スレッドの欄など）の内側に収める（狭ければ幅を縮め、横にずらす）. */
def fit(el: dom.HTMLElement): Unit = {
  val Margin = 4.0
  var lo = 0.0
  var hi = dom.window.innerWidth.toDouble
  var p = el.parentElement
  while (p != null) {
    if (dom.window.getComputedStyle(p).overflowX != "visible") {
      val r = p.getBoundingClientRect()
      lo = math.max(lo, r.left); hi = math.min(hi, r.right)
    }
    p = p.parentElement
  }
  val room = hi - lo - Margin * 2
  if (room > 0 && el.getBoundingClientRect().width > room) el.style.width = s"${room}px"
  val r = el.getBoundingClientRect()
  val dx = if (r.left < lo + Margin) lo + Margin - r.left else if (r.right > hi - Margin) hi - Margin - r.right else 0.0
  if (dx != 0) el.style.transform = s"translateX(${dx}px)"
}

val Custom = "カスタム"
val Recent = "最近"
/** タブ（「最近」はいつも出す. まだ使ったものが無ければ、案内だけを出す）. */
def tabs(props: Props): List[String] = (Recent :: props.categories.map(_._1)) :+ Custom
def noRecent(s: State) = computed { showRecentTab(s).v && RecentEmojis.list.v.isEmpty }
def tabClass(s: State, t: String) = s.tab.mapC(x => if (x == t) "tab active" else "tab")
def emojis(s: State, props: Props) = s.tab.mapC(t => props.categories.find(_._1 == t).map(_._2).getOrElse(Nil))
def customs(s: State) = CustomEmojis.custom
def isCustom(s: State) = s.tab.mapC(_ == Custom)
def searching(s: State) = s.q.mapC(_.trim.nonEmpty)
def showTab(s: State) = computed { s.q.v.trim.isEmpty && s.tab.v != Custom && s.tab.v != Recent }
def showRecentTab(s: State) = computed { s.q.v.trim.isEmpty && s.tab.v == Recent }

/** 最近使ったもの（削除されたカスタム絵文字は出さない）. カスタム絵文字は画像の URL も. */
def recents = computed {
  val cs = CustomEmojis.custom.v.map(c => c.name -> c.url).toMap
  RecentEmojis.list.v.flatMap { e =>
    if (e.length > 2 && e.startsWith(":") && e.endsWith(":")) cs.get(e.drop(1).dropRight(1)).map(u => (e, Some(u)))
    else Some((e, None))
  }
}

/** 選ぶ（「最近」に覚えてから渡す）. */
def choose(props: Props, e: String): Unit = { RecentEmojis.use(e); props.onPick(e) }
def showCustomTab(s: State) = computed { s.q.v.trim.isEmpty && s.tab.v == Custom }
def found(s: State, props: Props) = s.q.mapC(q => EmojiSearch.search(q, props.categories.flatMap(_._2)))
def foundCustoms(s: State) = computed { val q = EmojiSearch.normalize(s.q.v.trim); if (q.isEmpty) Nil else CustomEmojis.custom.v.filter(_.name.contains(q)) }
def nothing(s: State, props: Props) = computed { s.q.v.trim.nonEmpty && found(s, props).v.isEmpty && foundCustoms(s).v.isEmpty }
def title(e: String): String = EmojiSearch.name(e)

/** 検索欄が空のときの Esc で閉じる（文字があるときの Esc は、欄を空にする. ブラウザの既定）. */
def escape(s: State, props: Props, e: dom.Event): Unit = {
  val k = e.asInstanceOf[dom.KeyboardEvent]
  if (k.key == "Escape" && s.q.v.isEmpty) { k.preventDefault(); props.onClose(()) }
}

/** Enter で、いちばん上に出ているものを選ぶ. */
def pickFirst(s: State, props: Props): Unit =
  foundCustoms(s).v.headOption.map(c => ":" + c.name + ":").orElse(found(s, props).v.headOption).foreach(choose(props, _))

def upload(s: State, e: dom.Event): Unit = {
  val name = s.name.v.trim.toLowerCase
  Dom.takeFiles(e).headOption.foreach { file =>
    if (!name.matches("^[a-z0-9_+-]{2,32}$")) Toasts.show("名前は半角の英小文字・数字・_ + - の 2〜32 文字にしてください", error = true)
    else Toasts.report(s.act.run(CustomEmojis.add(name, file))) { _ =>
      Toasts.show(s"「:$name:」を登録しました"); s.name := ""; s.adding := false; CustomEmojis.load(force = true)
    }
  }
}

def remove(s: State, c: CustomEmojiItem): Unit = Dialog.confirm(s"カスタム絵文字「:${c.name}:」を削除しますか？", "削除する") {
  Toasts.report(CustomEmojis.remove(c.name))(_ => CustomEmojis.load(force = true))
}
</script>

<template>
  <div ref="s.root" :class='"picker" + (if (props.down) " down" else "") + (if (props.right) " right" else "")' @mousedown.stop="()">
    <form class="find" @submit.prevent="pickFirst(s, props)">
      <input type="search" v-model="s.q" ref="s.input" placeholder="絵文字を探す（例: いいね、笑顔、thumbs）" class="small-in"
        @keydown="escape(s, props, event)">
      <button type="button" class="ghost close" title="閉じる（Esc）" @click="props.onClose(())">✕</button>
    </form>
    <div class="tabs-row">
      <button v-for="t in tabs(props)" type="button" :class="tabClass(s, t)" @click="s.tab := t">{{ t }}</button>
    </div>
    <div v-if="searching(s)" class="grid">
      <button v-for="c in foundCustoms(s)" :key="c.name" type="button" class="em" :title='":" + c.name + ":"' @click='choose(props, ":" + c.name + ":")'>
        <img :src="c.url" alt="" class="cemoji"></button>
      <button v-for="e in found(s, props)" type="button" class="em" :title="title(e)" @click="choose(props, e)">{{ e }}</button>
    </div>
    <p v-if="nothing(s, props)" class="muted small none">見つかりません（漢字の名前は漢字で探してください。例: 笑顔）</p>
    <p v-if="noRecent(s)" class="muted small none">まだありません。絵文字を選ぶと、ここに新しい順に出ます（この端末に覚えます）</p>
    <div v-if="showRecentTab(s)" class="grid">
      <button v-for="r in recents" :key="r._1" type="button" class="em" :title='r._2.fold(title(r._1))(_ => r._1)' @click="choose(props, r._1)">
        <img v-if="r._2.isDefined" :src='r._2.getOrElse("")' alt="" class="cemoji"><template v-else>{{ r._1 }}</template></button>
    </div>
    <div v-if="showTab(s)" class="grid">
      <button v-for="e in emojis(s, props)" type="button" class="em" :title="title(e)" @click="choose(props, e)">{{ e }}</button>
    </div>
    <div v-if="showCustomTab(s)" class="custom">
      <div class="row"><span class="grow"></span>
        <button type="button" class="small" @click="s.adding := !s.adding.v">＋ 登録</button></div>
      <div v-if="s.adding" class="add row">
        <input type="text" v-model="s.name" placeholder="名前（例: lgtm）" class="small-in">
        <label class="btn small">画像を選ぶ<input type="file" accept="image/png,image/jpeg,image/gif,image/webp" class="hidden" @change="upload(s, event)"></label>
        <span v-if="s.act.busy" class="muted small">登録中…</span>
      </div>
      <div class="grid">
        <span v-for="c in customs(s)" :key="c.name" class="cwrap">
          <button type="button" class="em" :title='":" + c.name + ":（" + c.createdBy.getOrElse("") + "）"' @click='choose(props, ":" + c.name + ":")'>
            <img :src="c.url" alt="" class="cemoji"></button>
          <button type="button" class="del" title="削除" @click="remove(s, c)">×</button>
        </span>
      </div>
      <p v-if="customs(s).mapC(_.isEmpty)" class="muted small">カスタム絵文字はまだありません（PNG・GIF など。512KB まで）</p>
    </div>
  </div>
</template>

<style scoped>
.picker { position: absolute; bottom: 1.9rem; left: 0; z-index: 30; width: 320px; background: var(--surface); border: 1px solid var(--line);
  border-radius: 10px; padding: 6px; box-shadow: 0 8px 10px -5px rgba(0, 0, 0, .2), 0 16px 24px 2px rgba(0, 0, 0, .14), 0 6px 30px 5px rgba(0, 0, 0, .12); }
.picker.down { bottom: auto; top: 1.9rem; left: auto; right: 0; }
.picker.right { left: auto; right: 0; }
.tabs-row { display: flex; gap: 2px; overflow-x: auto; scrollbar-width: none; border-bottom: 1px solid var(--line); margin-bottom: 4px; }
.tab { border: none; background: none; font-size: .72rem; padding: .25rem .45rem; border-radius: 6px 6px 0 0; color: var(--muted); }
.tab.active { color: var(--accent); box-shadow: inset 0 -2px 0 var(--accent); }
.close { flex: none; font-size: .85rem; padding: 0 .5rem; margin-left: 4px; }
.grid { display: grid; grid-template-columns: repeat(8, 1fr); gap: 1px; max-height: 210px; overflow-y: auto; }
.em { border: none; background: none; font-size: 1.2rem; padding: .2rem; justify-content: center; border-radius: 6px; }
.em:hover { background: var(--hover); }
.cemoji { width: 22px; height: 22px; object-fit: contain; }
.cwrap { position: relative; }
.del { position: absolute; top: -2px; right: -2px; border: none; background: var(--danger); color: #fff; font-size: .6rem; border-radius: 50%;
  width: 14px; height: 14px; padding: 0; justify-content: center; display: none; }
.cwrap:hover .del { display: inline-flex; }
.custom .row { margin-bottom: 4px; }
.find { display: flex; align-items: center; margin-bottom: 4px; }
.find input { flex: 1; min-width: 0; }
.none { margin: .4rem; }
.small-in { font-size: .8rem; padding: .2rem .4rem; }
.add { gap: .3rem; }
</style>

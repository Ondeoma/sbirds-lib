<script lang="scala">
import sbirds.web.Opt
import org.scalajs.dom

import scala.scalajs.js

// オートコンプリート（セレクトボックスの代わり）. 入力した文字で選択肢を絞り込み、上下キー・Enter で選ぶ.
// bind を渡すとその値を読み書きし、渡さなければ value を初期値にする. 選ぶと onChange に値を渡す.
// 選択肢が後から読み込まれるときは live（computed など）で渡す.
// onQuery を渡すと、入力のたびに（開いたときは空で）呼ぶ（サーバーでの検索など. そのときは filter = false で、手元で絞り込まない）.
// 一覧は画面に対して固定の位置に出す（横スクロールの表など、はみ出しを切る枠の中でも隠れないように）. 下に場所がなければ上に出す.
case class Props(options: List[Opt] = Nil,
                 live: Option[CRV[List[Opt]]] = None,
                 shows: Option[CRV[String]] = None,
                 value: String = "",
                 bind: Option[RV[String]] = None,
                 onChange: String => Unit = _ => (),
                 onQuery: String => Unit = _ => (),
                 placeholder: String = "選択…",
                 disabled: Boolean = false,
                 small: Boolean = false,
                 clearLabel: String = "",
                 keep: Boolean = true,
                 filter: Boolean = true)

case class State(sel: RV[String], open: RV[Boolean] = RV(false), q: RV[String] = RV(""), active: RV[Int] = RV(0),
                 input: ElementRef[dom.HTMLInputElement] = ElementRef(),
                 root: ElementRef[dom.HTMLElement] = ElementRef(),
                 pos: RV[String] = RV(""),
                 onScroll: js.Array[js.Function1[dom.Event, Unit]] = js.Array())

def initState(props: Props) = State(RV(props.bind.map(_.v).getOrElse(props.value)))

def current(s: State, props: Props): RV[String] = props.bind.getOrElse(s.sel)

/** 今の値（shows を渡したときはそれを表示する. 例: 検索欄の条件から読んだ値）. */
def now(s: State, props: Props): String = props.shows.map(_.v).getOrElse(current(s, props).v)

/** 選択肢（clearLabel があれば先頭に「空」の選択肢）. */
def all(props: Props): List[Opt] = (if (props.clearLabel.nonEmpty) List(Opt("", props.clearLabel)) else Nil) ++ props.live.map(_.v).getOrElse(props.options)

/** 候補が入力に当たるか（全角・半角、英字の大小、カタカナ・ひらがなの違いは問わない）. */
def matches(o: Opt, q: String): Boolean =
  sbirds.shared.TextFold.contains(o.label, q) || (q.trim.nonEmpty && (sbirds.shared.TextFold.contains(o.hint, q) ||
    sbirds.shared.TextFold(o.value) == sbirds.shared.TextFold(q.trim)))

def filtered(s: State, props: Props) = computed { val q = s.q.v; if (props.filter) all(props).filter(matches(_, q)) else all(props) }

def selected(s: State, props: Props) = computed { val v = now(s, props); all(props).find(_.value == v) }

/** 入力欄の表示: 開いている間は入力中の文字、閉じているときは選んでいるものの名前. */
def shown(s: State, props: Props) = computed {
  if (s.open.v) s.q.v else selected(s, props).v.map(o => o.label).getOrElse("")
}

/**
 * 固定の位置の基準になる祖先（transform・filter・backdrop-filter などがあると、画面ではなくその要素が基準になる. ダイアログの背景など）.
 * なければ None（画面が基準）.
 */
def fixedBase(el: dom.HTMLElement): Option[dom.HTMLElement] = {
  def isBase(e: dom.HTMLElement): Boolean = {
    val c = dom.window.getComputedStyle(e)
    def has(p: String) = { val v = c.getPropertyValue(p); v.nonEmpty && v != "none" }
    has("transform") || has("filter") || has("backdrop-filter") || has("-webkit-backdrop-filter") || has("perspective") ||
    c.getPropertyValue("contain").matches(".*(paint|layout|strict|content).*") || c.getPropertyValue("will-change").matches(".*(transform|filter).*")
  }
  Iterator.iterate(el.parentElement)(_.parentElement).takeWhile(_ != null).find(isBase)
}

/** 一覧の位置（画面に対して固定）. 下に場所が足りず、上のほうが広ければ上に出す. */
def place(s: State): Unit = s.root.foreach { el =>
  val r = el.getBoundingClientRect()
  val vh = dom.window.innerHeight
  val below = vh - r.bottom - 8
  val above = r.top - 8
  val up = below < 200 && above > below
  val maxH = math.max(80.0, math.min(280.0, (if (up) above else below) - 4))
  // 基準の祖先があれば、その中の位置に直す（祖先のスクロールも足す）
  val (dx, dy) = fixedBase(el).map { b =>
    val br = b.getBoundingClientRect()
    (br.left + b.clientLeft - b.scrollLeft, br.top + b.clientTop - b.scrollTop)
  }.getOrElse((0.0, 0.0))
  val y = if (up) s"top:${r.top - 4 - dy}px;transform:translateY(-100%)" else s"top:${r.bottom + 4 - dy}px"
  // 長い候補は「…」で切る. 画面の右にははみ出さない（欄より狭くはしない）
  val maxW = math.max(r.width, math.min(360.0, dom.document.documentElement.clientWidth - r.left - 8))
  s.pos := s"$y;left:${r.left - dx}px;min-width:${r.width}px;max-width:${maxW}px;max-height:${maxH}px"
}

/** 開いている間に画面や枠がスクロール・リサイズしたら、一覧を付いていかせる. */
def mounted(s: State, props: Props): Unit = {
  val h: js.Function1[dom.Event, Unit] = _ => if (s.open.v) place(s)
  s.onScroll.push(h)
  dom.window.addEventListener("scroll", h, true)
  dom.window.addEventListener("resize", h)
}

def unmounted(s: State, props: Props): Unit = s.onScroll.foreach { h =>
  dom.window.removeEventListener("scroll", h, true)
  dom.window.removeEventListener("resize", h)
}

def openList(s: State, props: Props): Unit = if (!props.disabled && !s.open.v) {
  place(s)
  s.q := ""
  s.active := math.max(0, all(props).indexWhere(_.value == now(s, props)))
  s.open := true
  props.onQuery("")
  s.input.foreach(_.select())
}

def choose(s: State, props: Props, o: Opt): Unit = {
  s.open := false
  if (props.keep) current(s, props) := o.value
  props.onChange(o.value)
  s.input.foreach(_.blur())
}

def key(s: State, props: Props, e: dom.Event): Unit = {
  val k = e.asInstanceOf[dom.KeyboardEvent]
  val list = filtered(s, props).v
  // 変換を確定する Enter などは、選ぶ操作にしない
  k.key match {
    case "ArrowDown" => k.preventDefault(); if (!s.open.v) openList(s, props) else s.active := math.min(list.size - 1, s.active.v + 1)
    case "ArrowUp"   => k.preventDefault(); s.active := math.max(0, s.active.v - 1)
    case "Enter"     => k.preventDefault(); if (s.open.v) list.lift(s.active.v).foreach(choose(s, props, _)) else openList(s, props)
    case "Escape"    => if (s.open.v) { k.preventDefault(); k.stopPropagation(); s.open := false }
    case "Tab"       => s.open := false
    case _           => ()
  }
}

def typed(s: State, props: Props, v: String): Unit = { s.q := v; s.active := 0; if (!s.open.v) { place(s); s.open := true }; props.onQuery(v) }


def itemClass(s: State, i: Int) = s.active.mapC(a => if (a == i) "opt active" else "opt")
def cls(props: Props): String = "combo" + (if (props.small) " small" else "") + (if (props.disabled) " disabled" else "")
def indexed(s: State, props: Props) = filtered(s, props).mapC(_.zipWithIndex)
def selIcon(s: State, props: Props) = selected(s, props).mapC(_.map(_.icon).getOrElse(""))
def selColor(s: State, props: Props) = selected(s, props).mapC(_.map(o => if (o.color.isEmpty) "display:none" else s"background:${o.color}").getOrElse("display:none"))
def selUser(s: State, props: Props) = selected(s, props).mapC(_.flatMap(_.user).toList)
def swatch(o: Opt): String = s"background:${o.color}"
</script>

<template>
  <div ref="s.root" :class="cls(props)" v-click-outside="s.open := false">
    <span class="lead">
      <span class="dot" :style="selColor(s, props)"></span>{{ selIcon(s, props) }}<template v-for="u in selUser(s, props)"><Avatar :user="Some(u)" :size="18" /></template>
    </span>
    <input ref="s.input" type="text" :value="shown(s, props)" :placeholder="props.placeholder" :disabled="props.disabled" autocomplete="off"
      @focus="openList(s, props)" @click="openList(s, props)" @input="typed(s, props, event.value)" @keydown.noime="key(s, props, event)">
    <span class="caret">▾</span>
    <div v-if="s.open" class="list" :style="s.pos">
      <div v-for="oi in indexed(s, props)" :class="itemClass(s, oi._2)" @mousedown.prevent="choose(s, props, oi._1)">
        <span v-if="oi._1.color.nonEmpty" class="dot" :style="swatch(oi._1)"></span>
        <span v-if="oi._1.icon.nonEmpty" class="ic">{{ oi._1.icon }}</span>
        <Avatar v-if="oi._1.user.isDefined" :user="oi._1.user" :size="20" />
        <span class="grow" :title="oi._1.label">{{ oi._1.label }}</span>
        <span v-if="oi._1.hint.nonEmpty" class="muted small hint">{{ oi._1.hint }}</span>
      </div>
      <div v-if="filtered(s, props).mapC(_.isEmpty)" class="none muted small">該当するものがありません</div>
    </div>
  </div>
</template>

<style scoped>
.combo { position: relative; display: flex; align-items: center; border: 1px solid var(--line); border-radius: 7px; background: var(--bg);
  min-width: 6rem; max-width: 100%; }
.combo:focus-within { border-color: var(--accent); box-shadow: 0 0 0 3px var(--accent-weak); }
.combo.disabled { opacity: .6; }
.combo input { border: none; background: transparent; box-shadow: none !important; flex: 1; min-width: 0; padding: .35rem .2rem .35rem .3rem; cursor: pointer; }
.combo input:focus { cursor: text; }
.combo.small input { padding: .2rem .2rem .2rem .25rem; font-size: .82rem; }
.lead { display: inline-flex; align-items: center; gap: .25rem; padding-left: .45rem; flex: none; }
.lead:empty { padding-left: .2rem; }
.caret { color: var(--muted); font-size: .7rem; padding: 0 .45rem; pointer-events: none; }
.dot { width: 10px; height: 10px; border-radius: 50%; display: inline-block; flex: none; }
.list { position: fixed; max-height: 280px; overflow-y: auto; z-index: 1500;
  background: var(--surface); border: 1px solid var(--line); border-radius: 9px; padding: 4px;
  box-shadow: 0 8px 10px -5px rgba(0, 0, 0, .2), 0 16px 24px 2px rgba(0, 0, 0, .14), 0 6px 30px 5px rgba(0, 0, 0, .12); }
.opt { display: flex; align-items: center; gap: .45rem; padding: .38rem .55rem; border-radius: 6px; cursor: pointer; font-size: .88rem; white-space: nowrap; }
.opt.active { background: var(--accent-weak); color: var(--accent); }
.opt .grow { min-width: 0; overflow: hidden; text-overflow: ellipsis; }
.ic, .hint { flex: none; }
.ic { width: 1.2em; text-align: center; }
.none { padding: .45rem .6rem; }
</style>

// 絵文字の日本語・英語の名前の表（modules/web/.../EmojiNameData.scala）を、Unicode の CLDR の注釈から作る。
// 使い方（CLDR を新しくしたときだけ）:
//   npm pack cldr-annotations-full cldr-annotations-derived-full   # 作業用のフォルダで。展開して package/ を取り出す
//   node tools/emoji-names.mjs <cldr-annotations-full の package> <cldr-annotations-derived-full の package> > modules/web/src/main/scala/sbirds/web/EmojiNameData.scala
// 絵文字だけ（RGI_Emoji）を残し、肌の色の違い・部品（肌の色・髪型）だけのものは除く。
import { readFileSync } from 'node:fs'

const [full, derived] = process.argv.slice(2)
if (!full || !derived) {
  console.error('使い方: node tools/emoji-names.mjs <cldr-annotations-full/package> <cldr-annotations-derived-full/package>')
  process.exit(1)
}
const load = (dir, kind, lang) =>
  JSON.parse(readFileSync(`${dir}/${kind}/${lang}/annotations.json`, 'utf8'))[kind].annotations
const merged = (lang) => ({ ...load(full, 'annotations', lang), ...load(derived, 'annotationsDerived', lang) })
const en = merged('en')
const ja = merged('ja')

const rgi = /^\p{RGI_Emoji}$/v
const skin = /[\u{1F3FB}-\u{1F3FF}]/u
const component = /^[\u{1F3FB}-\u{1F3FF}\u{1F9B0}-\u{1F9B3}]$/u
// CLDR のキーは FE0F（絵文字で出す印）を省いていることがある。付けると RGI になるなら付ける
const toRgi = (k) => {
  if (rgi.test(k)) return k
  const tail = k + '️'
  if (rgi.test(tail)) return tail
  const first = [...k]
  const head = first[0] + '️' + first.slice(1).join('')
  return rgi.test(head) ? head : null
}
const clean = (s) => s.replace(/[\t\n|]/g, ' ').trim()
// 名前（「旗: 日本」「家族: 男性, 女性」など）は、区切った語でも探せるようにする
const words = (a) => {
  const ws = [...(a?.tts ?? []), ...(a?.default ?? [])].map((w) => clean(w).toLowerCase())
  const parts = (a?.tts ?? []).flatMap((n) => clean(n).toLowerCase().split(/[:,、\s]+/)).filter((w) => w.length > 0)
  return [...new Set([...ws, ...parts])]
}

const rows = []
const seen = new Set()
for (const key of Object.keys(en)) {
  if (skin.test(key) || component.test(key)) continue
  const e = toRgi(key)
  if (!e || seen.has(e)) continue
  seen.add(e)
  const nameJa = clean(ja[key]?.tts?.[0] ?? '')
  const nameEn = clean(en[key]?.tts?.[0] ?? '')
  const keys = [...new Set([...words(ja[key]), ...words(en[key])])].join('|')
  rows.push([e, nameJa, nameEn, keys].join('\t'))
}
// コードポイントの順（似た絵文字が近くに並ぶ）
rows.sort((a, b) => {
  const x = [...a.split('\t')[0]].map((c) => c.codePointAt(0))
  const y = [...b.split('\t')[0]].map((c) => c.codePointAt(0))
  for (let i = 0; i < Math.min(x.length, y.length); i++) if (x[i] !== y[i]) return x[i] - y[i]
  return x.length - y.length
})

// 1 つの文字列定数が大きくなりすぎないよう、束に分ける
const chunks = []
let cur = []
let size = 0
for (const r of rows) {
  if (size + r.length > 12000 && cur.length) { chunks.push(cur.join('\n')); cur = []; size = 0 }
  cur.push(r)
  size += r.length + 1
}
if (cur.length) chunks.push(cur.join('\n'))
const lit = (s) => JSON.stringify(s)

process.stdout.write(`package sbirds.web

// tools/emoji-names.mjs が Unicode CLDR ${JSON.parse(readFileSync(`${full}/package.json`, 'utf8')).version} の注釈から作った（直接直さない）.
// 1 行に 1 つ: 絵文字 TAB 日本語の名前 TAB 英語の名前 TAB 検索の語（| 区切り. 小文字）.
// Unicode の注釈のデータは Unicode License v3（https://www.unicode.org/license.txt）.
private[web] object EmojiNameData {

  // scalafmt: { maxColumn = 100000 }
  val chunks: List[String] = List(
${chunks.map((c) => '    ' + lit(c)).join(',\n')}
  )
}
`)
console.error(`${rows.length} 個`)

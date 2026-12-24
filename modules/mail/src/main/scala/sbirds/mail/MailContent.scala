package sbirds.mail

/** メールの中身の部品. */
enum MailBlock {

  /** 文章の段落（改行はそのまま改行にする）. */
  case Text(text: String)

  /** 押すボタン（HTML）. 文字の本文では URL だけを書く. HTML でも、ボタンの下に URL をそのまま書く（押せないとき・行き先を確かめるため）. */
  case Button(label: String, url: String)

  /** ワンタイムコードなど、大きく目立たせる値. */
  case Code(value: String)

  /** 小さく出す注意書き（心当たりがない場合など）. */
  case Note(text: String)

  /** 本文の見出し（url があればリンクにする. 例: タスクのキーと題名）. */
  case Heading(text: String, url: Option[String] = None)

  /** 項目の変更の前後（短い値は「前 → 後」、複数行・長い値は行の差分で出す）. */
  case Changes(rows: List[MailChange])

  /** 引用（コメントの本文など）. by は書いた人など、上に小さく出す. */
  case Quote(text: String, by: Option[String] = None)
}

/** 項目の変更. before・after は表示する文字（空なら「（なし）」と出す）. */
final case class MailChange(label: String, before: String, after: String) {

  /** 行の差分で出すか（どちらかが複数行か、長い）. */
  def long: Boolean = Seq(before, after).exists(v => v.contains('\n') || v.length > MailChange.ShortMax)
}

object MailChange {
  val ShortMax = 60
  val Empty = "（なし）"
}

/** 行の差分（最長共通部分列. 大きすぎるときは、前を全部消して後を全部足したものにする）. */
object LineDiff {
  enum Op {
    case Same(line: String)
    case Del(line: String)
    case Add(line: String)

    /** 同じ行が続くところを省いた（n 行）. */
    case Skip(n: Int)
  }

  /** 差分を計算する上限（行の数の積）. */
  val MaxCells = 250000

  def apply(before: String, after: String, context: Int = 2): List[Op] = {
    val (a, b) = (lines(before), lines(after))
    val ops =
      if a.length.toLong * b.length > MaxCells then a.map(Op.Del(_)).toList ++ b.map(Op.Add(_))
      else lcs(a, b)
    collapse(ops, context)
  }

  private def lines(s: String): Vector[String] = if s.isEmpty then Vector.empty else s.split("\n", -1).toVector

  private def lcs(a: Vector[String], b: Vector[String]): List[Op] = {
    val (n, m) = (a.length, b.length)
    val t = Array.ofDim[Int](n + 1, m + 1)
    for (i <- n - 1 to 0 by -1; j <- m - 1 to 0 by -1)
      t(i)(j) = if a(i) == b(j) then t(i + 1)(j + 1) + 1 else math.max(t(i + 1)(j), t(i)(j + 1))
    val out = List.newBuilder[Op]
    var (i, j) = (0, 0)
    while (i < n || j < m) {
      if i < n && j < m && a(i) == b(j) then { out += Op.Same(a(i)); i += 1; j += 1 }
      else if j < m && (i == n || t(i)(j + 1) >= t(i + 1)(j)) then { out += Op.Add(b(j)); j += 1 }
      else { out += Op.Del(a(i)); i += 1 }
    }
    // 同じ場所の削除と追加は、削除を先に並べる（読みやすさ）
    reorder(out.result())
  }

  private def reorder(ops: List[Op]): List[Op] = {
    val res = List.newBuilder[Op]
    var rest = ops
    while (rest.nonEmpty) {
      rest.head match {
        case _: Op.Same | _: Op.Skip => res += rest.head; rest = rest.tail
        case _ =>
          val (chunk, after) = rest.span(o => o.isInstanceOf[Op.Del] || o.isInstanceOf[Op.Add])
          res ++= chunk.collect { case d: Op.Del => d } ++ chunk.collect { case a: Op.Add => a }
          rest = after
      }
    }
    res.result()
  }

  /** 変わったところから context 行より離れた、同じ行の続きを Skip にまとめる. */
  private def collapse(ops: List[Op], context: Int): List[Op] = {
    val v = ops.toVector
    val changed = v.map(!_.isInstanceOf[Op.Same])
    if !changed.contains(true) then Nil
    else {
      // いちばん近い変更行までの距離（前から・後ろからの 2 回で求める. 行の数に比例する時間）
      val far = v.size + context + 1
      def distance(flags: Vector[Boolean]) = flags.scanLeft(far)((d, c) => if c then 0 else d + 1).tail
      val keep = distance(changed).zip(distance(changed.reverse).reverse).map((a, b) => math.min(a, b) <= context)
      val res = List.newBuilder[Op]
      var skipped = 0
      // 省くのが 1 行だけなら、省かずに出す
      def flush(i: Int): Unit = {
        if skipped == 1 then res += v(i - 1) else if skipped > 1 then res += Op.Skip(skipped)
        skipped = 0
      }
      v.indices.foreach { i =>
        if keep(i) then { flush(i); res += v(i) }
        else skipped += 1
      }
      flush(v.size)
      res.result()
    }
  }
}

/**
 * メールの中身. 同じ中身から、文字の本文（text）と HTML（html）を作る（両方を送るので、文言を二重に書かない）.
 * HTML は外部の画像・スクリプト・追跡を使わず、値はすべてエスケープする.
 */
final case class MailContent(blocks: List[MailBlock]) {
  import MailBlock.*
  import MailContent.*

  def text: String =
    blocks.map {
      case Text(t) => t
      case Button(_, u) => u
      case Code(v) => v
      case Note(t) => t
      case Heading(t, u) => u.fold(t)(x => s"$t\n$x")
      case Changes(rows) => rows.map(changeText).mkString("\n")
      case Quote(t, by) => by.fold("")(_ + "\n") + t.split("\n", -1).map("> " + _).mkString("\n")
    }.mkString("", "\n\n", "\n")

  def html(title: String): String = {
    val body = blocks.map {
      case Text(t) => s"""<p style="margin:0 0 16px;line-height:1.7">${lines(t)}</p>"""
      case Button(l, u) =>
        val link = if safeUrl(u) then
          s"""<a href="${escape(u)}" style="color:#4f46e5;word-break:break-all">${escape(u)}</a>"""
        else escape(u)
        val button =
          if safeUrl(u) then
            s"""<p style="margin:8px 0 12px"><a href="${escape(u)}" style="display:inline-block;background:#4f46e5;color:#ffffff;text-decoration:none;font-weight:bold;padding:12px 24px;border-radius:8px">${escape(
                l
              )}</a></p>"""
          else ""
        s"""$button<p style="margin:0 0 16px;font-size:13px;color:#64748b;line-height:1.6">ボタンを押せないときは、次の URL をブラウザで開いてください。<br>$link</p>"""
      case Code(v) =>
        s"""<p style="margin:8px 0 16px;font-size:28px;font-weight:bold;letter-spacing:6px;font-family:Menlo,Consolas,monospace">${escape(
            v
          )}</p>"""
      case Note(t) => s"""<p style="margin:0 0 12px;font-size:13px;color:#64748b;line-height:1.6">${lines(t)}</p>"""
      case Heading(t, u) =>
        val inner = u.filter(safeUrl).fold(escape(t))(x =>
          s"""<a href="${escape(x)}" style="color:#0f172a;text-decoration:none">${escape(t)}</a>"""
        )
        s"""<p style="margin:0 0 12px;font-size:17px;font-weight:bold;line-height:1.5">$inner</p>"""
      case Changes(rows) =>
        s"""<table role="presentation" cellpadding="0" cellspacing="0" style="width:100%;border-collapse:collapse;margin:0 0 16px;font-size:14px;line-height:1.6">${rows
            .map(changeHtml)
            .mkString}<tr><td colspan="2" style="border-top:1px solid #e2e8f0"></td></tr></table>"""
      case Quote(t, by) =>
        val head = by.fold("")(b => s"""<div style="font-size:12px;color:#64748b;margin:0 0 4px">${escape(b)}</div>""")
        s"""<div style="margin:0 0 16px;padding:10px 14px;background:#f8fafc;border-left:4px solid #a5b4fc;border-radius:0 6px 6px 0">$head<div style="line-height:1.7;word-break:break-word">${lines(
            t
          )}</div></div>"""
    }.mkString("\n")
    s"""<!DOCTYPE html>
<html lang="ja"><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${escape(
        title
      )}</title></head>
<body style="margin:0;padding:24px 12px;background:#f1f5f9;color:#0f172a;font-family:-apple-system,BlinkMacSystemFont,'Hiragino Sans','Yu Gothic',Meiryo,sans-serif;font-size:15px">
<div style="max-width:560px;margin:0 auto;background:#ffffff;border:1px solid #e2e8f0;border-radius:12px;padding:28px 24px">
<p style="margin:0 0 20px;font-size:18px;font-weight:bold">${escape(title)}</p>
$body
</div></body></html>
"""
  }
}

object MailContent {
  def apply(blocks: MailBlock*): MailContent = MailContent(blocks.toList)

  /** HTML に入れる値のエスケープ（Html.escape と同じ）. */
  def escape(s: String): String = sbirds.shared.Html.escape(s)

  private def lines(s: String): String = s.split("\n", -1).map(escape).mkString("<br>")

  private def orEmpty(v: String): String = if v.trim.isEmpty then MailChange.Empty else v

  /** 変更の文字の本文（「項目: 前 → 後」. 長い値は、- と + の行の差分）. */
  def changeText(c: MailChange): String =
    if !c.long then s"${c.label}: ${orEmpty(c.before)} → ${orEmpty(c.after)}"
    else
      (s"${c.label}:" :: LineDiff(c.before, c.after).map {
        case LineDiff.Op.Same(l) => s"    $l"
        case LineDiff.Op.Del(l) => s"  - $l"
        case LineDiff.Op.Add(l) => s"  + $l"
        case LineDiff.Op.Skip(n) => s"    …（$n 行 変わらず）"
      }).mkString("\n")

  private val cell = "padding:8px 10px;border-top:1px solid #e2e8f0;vertical-align:top"
  private val labelCell = s"$cell;color:#64748b;white-space:nowrap;width:1%;font-size:13px"
  private val delStyle = "background:#fef2f2;color:#991b1b"
  private val addStyle = "background:#ecfdf5;color:#065f46"

  private def value(v: String, style: String, extra: String): String =
    if v.trim.isEmpty then s"""<span style="color:#94a3b8;font-style:italic">${MailChange.Empty}</span>"""
    else s"""<span style="$style;padding:1px 6px;border-radius:4px;$extra">${escape(v)}</span>"""

  /** 変更の HTML（短い値は 1 行に「前 → 後」. 長い値は、項目の名前の下に行の差分）. */
  def changeHtml(c: MailChange): String =
    if !c.long then
      s"""<tr><td style="$labelCell">${escape(c.label)}</td><td style="$cell">${value(
          c.before,
          delStyle,
          "text-decoration:line-through"
        )} <span style="color:#94a3b8">→</span> ${value(c.after, addStyle, "font-weight:bold")}</td></tr>"""
    else {
      val row = "padding:2px 8px;white-space:pre-wrap;word-break:break-word"
      val body = LineDiff(c.before, c.after).map {
        case LineDiff.Op.Same(l) => s"""<div style="$row;color:#475569">${escape(l)}</div>"""
        case LineDiff.Op.Del(l) =>
          s"""<div style="$row;$delStyle"><span style="user-select:none">− </span><del>${escape(l)}</del></div>"""
        case LineDiff.Op.Add(l) =>
          s"""<div style="$row;$addStyle"><span style="user-select:none">+ </span>${escape(l)}</div>"""
        case LineDiff.Op.Skip(n) =>
          s"""<div style="$row;color:#94a3b8;text-align:center;font-size:12px">…（$n 行 変わらず）</div>"""
      }.mkString
      s"""<tr><td colspan="2" style="$cell;color:#64748b;font-size:13px;padding-bottom:4px">${escape(
          c.label
        )}</td></tr><tr><td colspan="2" style="padding:0 10px 10px"><div style="border:1px solid #e2e8f0;border-radius:6px;overflow:hidden;font-size:13px;line-height:1.6">$body</div></td></tr>"""
    }

  /** リンクにしてよい URL（http・https だけ. javascript: などは文字として出す）. */
  def safeUrl(u: String): Boolean = {
    val l = u.trim.toLowerCase
    l.startsWith("https://") || l.startsWith("http://")
  }
}

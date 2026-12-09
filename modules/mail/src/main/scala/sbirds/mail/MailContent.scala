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

  /** HTML に入れる値のエスケープ. */
  def escape(s: String): String =
    s.flatMap {
      case '&' => "&amp;"
      case '<' => "&lt;"
      case '>' => "&gt;"
      case '"' => "&quot;"
      case '\'' => "&#39;"
      case c => c.toString
    }

  private def lines(s: String): String = s.split("\n", -1).map(escape).mkString("<br>")

  /** リンクにしてよい URL（http・https だけ. javascript: などは文字として出す）. */
  def safeUrl(u: String): Boolean = {
    val l = u.trim.toLowerCase
    l.startsWith("https://") || l.startsWith("http://")
  }
}

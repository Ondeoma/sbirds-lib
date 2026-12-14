package sbirds.shared

/**
 * CSV の読み書き（RFC 4180. "..." の中の改行・"" に対応. 画面とサーバーで共通）.
 *
 * 読むときは先頭の BOM を外し、改行は CRLF・LF・CR のどれでもよい. 書くときは表計算ソフトで数式として動かないよう、
 * 数式に見える値の先頭に ' を付ける（CSV インジェクションの対策. [[protect]]）.
 */
object Csv {

  /** 表計算ソフトが UTF-8 と分かるよう、書き出すファイルの先頭に付ける BOM. */
  val Bom = "﻿"

  /** 行ごとのセル（空の行も含む. 最後の改行の後は行にしない）. */
  def parse(text: String): List[List[String]] = parseNumbered(text).map(_._2)

  /** 空の行（どのセルも空白だけ）を飛ばして読む. */
  def parseNonBlank(text: String): List[List[String]] = parse(text).filter(nonBlank)

  /** 行ごとに（行の始まりの行番号〈1 始まり. "..." の中の改行も数える〉, セル）. 空の行も含む. */
  def parseNumbered(text: String): List[(Int, List[String])] = {
    val s = text.stripPrefix(Bom)
    val rows = List.newBuilder[(Int, List[String])]
    var row = List.newBuilder[String]
    val cell = new StringBuilder
    var quoted = false
    var line = 1
    var start = 1
    var pending = false // 最後の改行の後に文字があるか
    def endCell(): Unit = { row += cell.toString; cell.clear() }
    def endRow(): Unit = {
      endCell(); rows += (start -> row.result()); row = List.newBuilder[String]
      line += 1; start = line; pending = false
    }
    var i = 0
    while (i < s.length) {
      val c = s.charAt(i)
      if (quoted) {
        pending = true
        if (c == '"') {
          if (i + 1 < s.length && s.charAt(i + 1) == '"') { cell.append('"'); i += 1 }
          else quoted = false
        } else {
          if (c == '\n' || c == '\r' && !(i + 1 < s.length && s.charAt(i + 1) == '\n')) line += 1
          cell.append(c)
        }
      } else
        c match {
          case '"' => quoted = true; pending = true
          case ',' => endCell(); pending = true
          case '\r' =>
            if (i + 1 < s.length && s.charAt(i + 1) == '\n') i += 1
            endRow()
          case '\n' => endRow()
          case _ => cell.append(c); pending = true
        }
      i += 1
    }
    if (pending) endRow()
    rows.result()
  }

  /** どれかのセルに空白以外がある行か. */
  def nonBlank(row: List[String]): Boolean = row.exists(_.trim.nonEmpty)

  private val FormulaHeads = "=+-@＝＋－＠"
  private val NumberRe = "^[+-]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?$".r

  /**
   * 表計算ソフトで数式として動きうる値か. タブ・CR・LF で始まる値と、先頭の空白を除いて = + - @（全角の ＝ ＋ － ＠ も）で
   * 始まる値（ただし -5・+1.5 のような数そのものは式にならないので除く）.
   */
  def formulaLike(v: String): Boolean =
    v.headOption.exists("\t\r\n".contains(_)) || {
      val t = v.dropWhile(_.isWhitespace)
      t.headOption.exists(FormulaHeads.contains(_)) && !NumberRe.matches(t)
    }

  /** 数式に見える値の先頭に ' を付ける. */
  def protect(v: String): String = if (formulaLike(v)) "'" + v else v

  /** [[protect]] で付けた ' を外す（書き出した CSV を読み戻すとき）. */
  def unprotect(v: String): String = if (v.startsWith("'") && formulaLike(v.substring(1))) v.substring(1) else v

  /** "..." で囲む（" は "" にする）. */
  def quote(v: String): String = "\"" + v.replace("\"", "\"\"") + "\""

  /** 書き出す 1 セル（数式の対策をし、, " 改行を含むときだけ "..." で囲む）. */
  def cell(v: String): String = {
    val t = protect(v)
    if (t.exists(c => c == ',' || c == '"' || c == '\n' || c == '\r')) quote(t) else t
  }

  /** 書き出す 1 セル（数式の対策をし、いつも "..." で囲む）. */
  def quoted(v: String): String = quote(protect(v))

  /** 1 行（末尾に CRLF）. */
  def line(cells: List[String]): String = cells.map(cell).mkString(",") + "\r\n"

  /** CSV のファイルの中身（先頭に BOM、各行は CRLF で終わる）. */
  def render(rows: List[List[String]]): String = Bom + rows.map(line).mkString
}

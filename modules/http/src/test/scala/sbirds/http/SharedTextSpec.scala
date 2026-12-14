package sbirds.http

import munit.FunSuite
import sbirds.shared.{Bytes, Csv, Html}

/** 画面とサーバーで共通の文字の扱い（Html・Bytes・Csv）. */
class SharedTextSpec extends FunSuite {

  test("Html.escape は & < > \" ' を文字参照にし、unescape で戻る") {
    val s = """<a href="x">Tom & 'Jerry'</a>"""
    assertEquals(Html.escape(s), "&lt;a href=&quot;x&quot;&gt;Tom &amp; &#39;Jerry&#39;&lt;/a&gt;")
    assertEquals(Html.unescape(Html.escape(s)), s)
  }

  test("Html.unescape は &amp; を最後に戻す（二重のエスケープを 1 段だけ戻す）") {
    assertEquals(Html.unescape("&amp;lt;b&amp;gt;"), "&lt;b&gt;")
    assertEquals(Html.unescape("a&nbsp;b&#x27;c"), "a b'c")
  }

  test("Html.text はタグを除き、空白をまとめる") {
    assertEquals(Html.text("<p>Hello\n <b>world</b> &amp; you</p>"), "Hello world & you")
  }

  test("Bytes.format") {
    assertEquals(Bytes.format(512), "512 B")
    assertEquals(Bytes.format(1536), "1.5 KB")
    assertEquals(Bytes.format(5L * 1024 * 1024), "5.0 MB")
    assertEquals(Bytes.format(3L * 1024 * 1024 * 1024), "3.00 GB")
  }

  test("Csv: 引用符・カンマ・改行・BOM を書いて読み戻す") {
    val rows = List(List("a,b", "c\"d", "改\n行"), List("x", "", "y"))
    val text = Csv.render(rows)
    assert(text.startsWith(Csv.Bom))
    assertEquals(Csv.parse(text), rows)
  }

  test("Csv.parse: CRLF・LF・CR、最後の改行の有無、空の行") {
    assertEquals(Csv.parse("a,b\r\nc\rd\n"), List(List("a", "b"), List("c"), List("d")))
    assertEquals(Csv.parse("a,\n\nb"), List(List("a", ""), List(""), List("b")))
    assertEquals(Csv.parseNonBlank("a\n , \nb\n"), List(List("a"), List("b")))
    assertEquals(Csv.parse(""), Nil)
  }

  test("Csv.parseNumbered は行の始まりの行番号を返す（\"...\" の中の改行も数える）") {
    assertEquals(Csv.parseNumbered("a\n\"x\ny\",b\nc"), List(1 -> List("a"), 2 -> List("x\ny", "b"), 4 -> List("c")))
  }

  test("Csv: 数式に見える値の先頭に ' を付ける（数そのもの・ふつうの文は付けない）") {
    assertEquals(
      Csv.line(List("=1+1", "-2+3", "- 箇条書き", "＝1", "\tx", " @x", "-5", "+1.5", "普通")),
      "'=1+1,'-2+3,'- 箇条書き,'＝1,'\tx,' @x,-5,+1.5,普通\r\n"
    )
    assertEquals(Csv.quoted("=1+1"), "\"'=1+1\"")
    assertEquals(Csv.quoted("a\"b"), "\"a\"\"b\"")
    assertEquals(Csv.unprotect(Csv.protect("=1+1")), "=1+1")
    assertEquals(Csv.unprotect("'abc"), "'abc")
  }
}

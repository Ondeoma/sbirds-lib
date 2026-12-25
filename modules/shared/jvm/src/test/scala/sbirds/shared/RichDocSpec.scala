package sbirds.shared

import io.circe.Json
import io.circe.parser.parse

import java.util.UUID

/** RichDoc: 本文（Tiptap の JSON）の変換と、受け取る文書の確かめ. */
class RichDocSpec extends munit.FunSuite {

  private object Doc extends RichDoc {
    override protected def atoms: Map[String, RichDoc.Atom] = Map(
      "ticket" -> RichDoc.Atom(
        n => n.hcursor.downField("attrs").get[String]("key").toOption.map(k => s"<b>${Html.escape(k)}</b>"),
        n => n.hcursor.downField("attrs").get[String]("key").getOrElse("")
      )
    )
    override protected def groupRoles: Set[String] = Set("r:all")
    override protected def maxDepth: Int = 10
    override protected def maxNodes: Int = 50
  }

  private def json(s: String): Json = parse(s).fold(throw _, identity)
  private def doc(content: String): Json = json(s"""{"type":"doc","content":[$content]}""")
  private def para(inline: String): Json = doc(s"""{"type":"paragraph","content":[$inline]}""")

  test("文字・属性はすべてエスケープし、知らない部品のタグは出さない") {
    val h = Doc.toHtml(para("""{"type":"text","text":"<script>x</script>"},{"type":"evil","attrs":{"on":"x"}}"""))
    assert(h.contains("&lt;script&gt;"), h)
    assert(!h.contains("<script") && !h.contains("evil"), h)
    val k = Doc.toHtml(para("""{"type":"ticket","attrs":{"key":"<i>1"}}"""))
    assert(k.contains("<b>&lt;i&gt;1</b>"), k)
  }

  test("リンクは http(s) などと、サイトの中のパスだけ") {
    List("https://example.com/a", "/tasks/1").foreach(u => assert(Doc.safeUrl(u).isDefined, u))
    List("javascript:alert(1)", "//evil.example", "/\\evil.example", "java\nscript:alert(1)", "data:text/html,x")
      .foreach(u => assertEquals(Doc.safeUrl(u), None, u))
  }

  test("文字の色は、決めた色名だけを data-fg に出す") {
    def html(color: String) = Doc.toHtml(para(
      s"""{"type":"text","text":"<急ぎ>","color":"$color","marks":[{"type":"bold"}]}"""
    ))
    assertEquals(html("red"), """<p><span data-fg="red"><strong>&lt;急ぎ&gt;</strong></span></p>""")
    List("tomato", "red;x", "").foreach(c => assertEquals(html(c), "<p><strong>&lt;急ぎ&gt;</strong></p>", c))
  }

  test("独自の部品は、平文・Markdown では決めた文字になる") {
    val d = para("""{"type":"text","text":"見て "},{"type":"ticket","attrs":{"key":"T-1"}}""")
    assertEquals((Doc.toPlain(d), Doc.toMarkdown(d)), ("見て T-1", "見て T-1"))
  }

  test("メンション: 人とまとめての宛先（決めたものとグループだけ）を分けて読む") {
    val (u, g) = (UUID.randomUUID(), UUID.randomUUID())
    val d = para(List(u.toString, s"g:$g", "r:all", "r:nobody").map(i =>
      s"""{"type":"mention","attrs":{"id":"$i","label":"x"}}"""
    ).mkString(","))
    assertEquals(Doc.mentions(d), Set(u))
    assertEquals(Doc.groupMentions(d), Set(s"g:$g", "r:all"))
  }

  test("深すぎる・多すぎる文書と、doc でないものは受け付けない") {
    assert(Doc.valid(para("""{"type":"text","text":"a"}""")))
    assert(!Doc.valid(json("""{"type":"paragraph"}""")))
    val deep = (1 to 20).foldLeft("""{"type":"paragraph"}""")((s, _) => s"""{"type":"blockquote","content":[$s]}""")
    assert(!Doc.valid(doc(deep)))
    assert(!Doc.valid(doc(List.fill(60)("""{"type":"paragraph"}""").mkString(","))))
  }

  test("Markdown にして読み直しても、平文が変わらない") {
    val md = "# 見出し\n\n- a\n- b\n\n**太字** と `code`"
    val d = Doc.fromMarkdown(md)
    assertEquals(Doc.toPlain(Doc.fromMarkdown(Doc.toMarkdown(d))), Doc.toPlain(d))
    assert(Doc.isBlank(Doc.empty) && !Doc.isBlank(d))
  }
}

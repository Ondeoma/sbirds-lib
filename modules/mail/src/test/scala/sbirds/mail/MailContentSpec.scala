package sbirds.mail

import jakarta.mail.Session
import jakarta.mail.internet.{MimeMessage, MimeMultipart}

import java.util.Properties

class MailContentSpec extends munit.FunSuite {
  import MailBlock.*

  private val content = MailContent(
    Text("<b>田中</b> さん\n次のボタンを押してください。"),
    Button("確認する", "https://auth.example.com/verify-email?token=a&b=1"),
    Note("心当たりがない場合は、このメールを破棄してください。")
  )

  test("文字の本文: 段落を空行で分け、ボタンは URL だけを書く") {
    assertEquals(
      content.text,
      "<b>田中</b> さん\n次のボタンを押してください。\n\nhttps://auth.example.com/verify-email?token=a&b=1\n\n心当たりがない場合は、このメールを破棄してください。\n"
    )
  }

  test("HTML: 値をエスケープし、ボタンと URL の両方をリンクにする") {
    val h = content.html("sruru <テスト>")
    assert(h.contains("&lt;b&gt;田中&lt;/b&gt; さん<br>次のボタン"), h)
    assert(h.contains("<title>sruru &lt;テスト&gt;</title>"), h)
    assertEquals("""href="https://auth.example.com/verify-email\?token=a&amp;b=1"""".r.findAllIn(h).size, 2)
    assert(!h.contains("<b>田中"), h)
  }

  test("HTML: http・https 以外の URL はリンクにしない") {
    val h = MailContent(Button("押す", "javascript:alert(1)")).html("t")
    assert(!h.contains("href="), h)
    assert(h.contains("javascript:alert(1)"), h)
  }

  test("送信: HTML があれば、文字の本文と HTML の両方を入れる（multipart/alternative）") {
    val m = Mail.of("a@example.com", "a", "件名", content, "sruru")
    val msg = new MimeMessage(Session.getInstance(new Properties()))
    msg.setContent(SmtpMailer.body(m))
    msg.saveChanges()
    val mp = msg.getContent.asInstanceOf[MimeMultipart]
    assert(mp.getContentType.startsWith("multipart/alternative"), mp.getContentType)
    assertEquals(mp.getCount, 2)
    assert(mp.getBodyPart(0).isMimeType("text/plain"))
    assert(mp.getBodyPart(1).isMimeType("text/html"))
  }

  test("行の差分: 変わった行の前後 2 行を残し、離れた同じ行は省く") {
    import LineDiff.Op.*
    val before = (1 to 10).map(i => s"行$i").mkString("\n")
    val after = before.replace("行5", "行5を直した") + "\n行11"
    // 1 行だけなら省かない（行8）. 2 行以上なら省く（行1・行2）
    assertEquals(
      LineDiff(before, after),
      List(
        Skip(2),
        Same("行3"),
        Same("行4"),
        Del("行5"),
        Add("行5を直した"),
        Same("行6"),
        Same("行7"),
        Same("行8"),
        Same("行9"),
        Same("行10"),
        Add("行11")
      )
    )
    assertEquals(LineDiff("同じ", "同じ"), Nil)
    // 後ろの 1 行だけの省略は、省かずに出す
    assertEquals(LineDiff("1\n2\n3\n4", "x\n2\n3\n4").last, Same("4"))
  }

  test("変更: 短い値は「前 → 後」、長い値は行の差分. 値はエスケープし、空は（なし）") {
    val c = MailContent(
      Heading("SKEA-1 <題名>", Some("https://skea.example.com/tasks/SKEA-1")),
      Changes(List(
        MailChange("ステータス", "作業前", "完了"),
        MailChange("担当者", "", "田中"),
        MailChange("説明", "一行目\n二行目", "一行目\n<script>")
      )),
      Quote("こんにちは\n<b>よろしく</b>", Some("田中 さん"))
    )
    assertEquals(
      c.text,
      "SKEA-1 <題名>\nhttps://skea.example.com/tasks/SKEA-1\n\nステータス: 作業前 → 完了\n担当者: （なし） → 田中\n説明:\n    一行目\n  - 二行目\n  + <script>\n\n田中 さん\n> こんにちは\n> <b>よろしく</b>\n"
    )
    val h = c.html("課題管理")
    assert(h.contains("SKEA-1 &lt;題名&gt;</a>"), h)
    assert(h.contains("line-through"), h)
    assert(h.contains("<del>二行目</del>"), h)
    assert(h.contains("&lt;script&gt;") && !h.contains("<script>"), h)
    assert(h.contains("&lt;b&gt;よろしく&lt;/b&gt;"), h)
    assert(h.contains("（なし）"), h)
  }

  test("スレッド: References・In-Reply-To に、送信元のドメインの Message-ID を入れる") {
    assertEquals(Mail.threadId("task-1a2b\r\n<x>", "skea@mail.example.com"), "<thread.task-1a2bx@mail.example.com>")
  }
}

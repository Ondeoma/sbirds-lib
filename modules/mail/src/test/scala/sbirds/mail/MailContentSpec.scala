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
}

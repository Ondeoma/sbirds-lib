package sbirds.mail

import cats.effect.*
import jakarta.mail.*
import jakarta.mail.internet.{InternetAddress, MimeBodyPart, MimeMessage, MimeMultipart}

import java.util.{Date, Properties}

/** SMTPの接続設定。tls: "starttls"（既定・587番）| "ssl"（465番）| "none"（社内リレー等）。 */
final case class SmtpConfig(host: String,
                            port: Int = 587,
                            user: Option[String] = None,
                            password: Option[String] = None,
                            tls: String = "starttls",
                            from: String,
                            timeoutMillis: Int = 15000)

/**
 * メール. body は文字だけの本文. html があれば、文字の本文と HTML の両方を送る（multipart/alternative）.
 * thread を渡すと、同じ値のメールをメールソフトが 1 つのスレッドにまとめるよう、References・In-Reply-To を付ける（例: タスクの ID）.
 */
final case class Mail(to: String,
                      toName: String,
                      subject: String,
                      body: String,
                      html: Option[String] = None,
                      thread: Option[String] = None)

object Mail {

  /** 中身（MailContent）から、文字の本文と HTML の両方を持つメールを作る. title は HTML の見出し（サービスの名前など）. */
  def of(to: String, toName: String, subject: String, content: MailContent, title: String): Mail =
    Mail(to, toName, subject, content.text, Some(content.html(title)))

  /** ヘッダーに入れる値（改行などの制御文字を空白にする. ヘッダーの注入を防ぐ）. */
  def headerValue(s: String): String = s.map(c => if (c.isControl) ' ' else c).trim

  /** スレッドの Message-ID（<値@送信元のドメイン>. 値は英数字と . - _ だけにする）. */
  def threadId(thread: String, from: String): String = {
    val id = thread.filter(c => c.isLetterOrDigit && c < 128 || c == '.' || c == '-' || c == '_').take(200)
    val domain =
      from.reverse.takeWhile(_ != '@').reverse.filter(c => c.isLetterOrDigit && c < 128 || c == '.' || c == '-')
    s"<thread.$id@${if domain.isEmpty then "sbirds" else domain}>"
  }
}

trait Mailer {
  def send(m: Mail): IO[Unit]
}

/** Jakarta Mail による送信。本文は UTF-8。HTML があれば、文字の本文と HTML の両方を送る. */
final class SmtpMailer(cfg: SmtpConfig) extends Mailer {

  private val session: Session = {
    val p = new Properties()
    p.put("mail.smtp.host", cfg.host)
    p.put("mail.smtp.port", cfg.port.toString)
    p.put("mail.smtp.connectiontimeout", cfg.timeoutMillis.toString)
    p.put("mail.smtp.timeout", cfg.timeoutMillis.toString)
    p.put("mail.smtp.writetimeout", cfg.timeoutMillis.toString)
    cfg.tls match {
      case "ssl" =>
        p.put("mail.smtp.ssl.enable", "true")
        p.put("mail.smtp.ssl.checkserveridentity", "true")
      case "starttls" =>
        p.put("mail.smtp.starttls.enable", "true")
        p.put("mail.smtp.starttls.required", "true")
        p.put("mail.smtp.ssl.checkserveridentity", "true")
      case "none" => ()
      // 打ち間違いで黙って平文になる（認証情報も平文で流れる）のを防ぐ
      case other => throw new IllegalArgumentException(s"SMTP の tls の値が不正です: $other（starttls・ssl・none のいずれか）")
    }
    val auth = cfg.user.map { u =>
      p.put("mail.smtp.auth", "true")
      new Authenticator {
        override def getPasswordAuthentication = new PasswordAuthentication(u, cfg.password.getOrElse(""))
      }
    }
    Session.getInstance(p, auth.orNull)
  }

  def send(m: Mail): IO[Unit] = IO.blocking {
    val msg = new MimeMessage(session)
    msg.setFrom(new InternetAddress(Mail.headerValue(cfg.from)))
    msg.setRecipient(
      Message.RecipientType.TO,
      new InternetAddress(Mail.headerValue(m.to), Mail.headerValue(m.toName), "UTF-8")
    )
    msg.setSubject(Mail.headerValue(m.subject), "UTF-8")
    m.html match {
      case None => msg.setText(m.body, "UTF-8")
      case Some(_) => msg.setContent(SmtpMailer.body(m))
    }
    msg.setSentDate(new Date())
    m.thread.filter(_.nonEmpty).foreach { t =>
      val id = Mail.threadId(t, new InternetAddress(Mail.headerValue(cfg.from)).getAddress)
      msg.setHeader("References", id)
      msg.setHeader("In-Reply-To", id)
    }
    Transport.send(msg)
  }
}

object SmtpMailer {

  /** 文字の本文と HTML の両方（multipart/alternative）. HTML を表示しないメールソフトのために、文字の本文を先に入れる. */
  def body(m: Mail): MimeMultipart = {
    val text = new MimeBodyPart()
    text.setText(m.body, "UTF-8")
    val html = new MimeBodyPart()
    html.setContent(m.html.getOrElse(""), "text/html; charset=UTF-8")
    val alt = new MimeMultipart("alternative")
    alt.addBodyPart(text)
    alt.addBodyPart(html)
    alt
  }
}

/** 送らずに覚えておく（テスト・開発用）. */
final class MemoryMailer extends Mailer {
  val sent: Ref[IO, List[Mail]] = Ref.unsafe(Nil)

  def send(m: Mail): IO[Unit] = sent.update(_ :+ m)
}

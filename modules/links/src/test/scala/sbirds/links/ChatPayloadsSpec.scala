package sbirds.links

/** チャットの受信 Webhook の本文（Slack・Teams）. */
class ChatPayloadsSpec extends munit.FunSuite {

  test("Slack: リンクの表示の | と > は全角にする") {
    assertEquals(ChatPayloads.slackLink("https://x/p", "a|b>c"), "<https://x/p|a｜b＞c>")
  }

  test("Slack: username は指定したときだけ付ける") {
    assertEquals(ChatPayloads.slack("本文").noSpaces, """{"text":"本文"}""")
    assertEquals(ChatPayloads.slack("本文", Some("skorimako")).noSpaces, """{"username":"skorimako","text":"本文"}""")
  }

  test("Teams: Adaptive Card の本文と開くボタン") {
    val j = ChatPayloads.teams("本文", Some("開く" -> "https://x/p")).hcursor
    val card = j.downField("attachments").downN(0)
    assertEquals(j.get[String]("type"), Right("message"))
    assertEquals(card.get[String]("contentType"), Right("application/vnd.microsoft.card.adaptive"))
    assertEquals(card.downField("content").downField("body").downN(0).get[String]("text"), Right("本文"))
    assertEquals(card.downField("content").downField("actions").downN(0).get[String]("url"), Right("https://x/p"))
    val none = ChatPayloads.teams("本文").hcursor.downField("attachments").downN(0).downField("content")
    assertEquals(none.get[List[io.circe.Json]]("actions"), Right(Nil))
  }
}

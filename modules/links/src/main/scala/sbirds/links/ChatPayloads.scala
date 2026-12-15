package sbirds.links

import io.circe.Json
import io.circe.syntax.*

/**
 * チャットの受信 Webhook（Slack・Mattermost 互換、Teams のワークフロー）に送る本文.
 * {{{
 * ChatPayloads.slack(s"$text\n${ChatPayloads.slackLink(url, title)}")
 * ChatPayloads.teams(text, Some("skiwi で開く" -> url))
 * }}}
 */
object ChatPayloads {

  /** Slack の mrkdwn のリンク（`<url|表示>`）. 表示の `|`・`>` は全角にする（リンクの書式が崩れないように）. */
  def slackLink(url: String, label: String): String = s"<$url|${label.replace("|", "｜").replace(">", "＞")}>"

  /** Slack・Mattermost 互換の Incoming Webhook の本文（text は mrkdwn. username は送り手の表示名）. */
  def slack(text: String, username: Option[String] = None): Json =
    Json.obj("username" -> username.asJson, "text" -> text.asJson).dropNullValues

  /**
   * Teams のワークフロー（Webhook を受け取ってチャネルに投稿する）向けの Adaptive Card.
   * action は開くボタン（表示, URL）.
   */
  def teams(text: String, action: Option[(String, String)] = None): Json = {
    val body = Json.arr(Json.obj("type" -> "TextBlock".asJson, "text" -> text.asJson, "wrap" -> true.asJson))
    val actions = action.toList.map((label, url) =>
      Json.obj("type" -> "Action.OpenUrl".asJson, "title" -> label.asJson, "url" -> url.asJson)
    )
    Json.obj(
      "type" -> "message".asJson,
      "attachments" -> Json.arr(Json.obj(
        "contentType" -> "application/vnd.microsoft.card.adaptive".asJson,
        "content" -> Json.obj(
          "$schema" -> "http://adaptivecards.io/schemas/adaptive-card.json".asJson,
          "type" -> "AdaptiveCard".asJson,
          "version" -> "1.4".asJson,
          "body" -> body,
          "actions" -> Json.fromValues(actions)
        )
      ))
    )
  }
}

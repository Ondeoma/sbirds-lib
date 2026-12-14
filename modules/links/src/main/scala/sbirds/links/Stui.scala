package sbirds.links

import cats.effect.*
import cats.syntax.all.*
import io.circe.Json
import io.circe.syntax.*
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.client.Client
import sbirds.db.OutboxResult
import sbirds.net.NetGuard

import java.util.UUID
import scala.concurrent.duration.*

/** stui に投稿する通知. title は見出し（url があればリンクになる）、text は Markdown. */
final case class StuiMessage(title: String, text: String, url: String) {

  /**
   * 受信 Webhook の本文の text（見出しを太字のリンクにして、本文を続ける）. 見出しはここで plain にする.
   * 通知の API（StuiClient.notify）には title をそのまま送る（stui の側でエスケープする）.
   */
  def markdown: String = {
    val t = StuiMessage.plain(title)
    (if url.nonEmpty then s"**[$t]($url)**" else s"**$t**") + (if text.isEmpty then "" else "\n\n" + text)
  }
}

object StuiMessage {

  /** 差出人・件名など、利用者が書いた文字を Markdown の本文に埋めるときに無害にする（記号をバックスラッシュでエスケープし、改行を空白にする）. */
  def plain(s: String): String =
    s.replaceAll("[\\r\\n]+", " ").replaceAll("([\\\\`*_\\[\\]()<>#!|~])", "\\\\$1")
}

/** 投稿先に選べる stui のチャンネル（admin はチャンネルの管理者か）. */
final case class StuiChannel(id: String, name: String, kind: String, admin: Boolean)

/**
 * stui（チャット）への投稿（docs は stui の docs/integrations.md）.
 *  - notify: 本人が連携したトークンで、stui のボット（このサービスの名前）から本人への DM、または本人が参加しているチャンネルへ投稿する
 *  - channels: 投稿先に選べるチャンネル（本人が参加している公開・非公開のもの）
 *  - createHook・deleteHook: 本人の連携で、チャンネルの受信 Webhook を作る・消す
 * link の provider は "stui".
 */
final class StuiClient(val link: LinkClient) {

  /**
   * 本人のトークンで POST /api/apps/notify に送る（title・url は空なら送らない. text は MaxText まで）. 成功なら stui の応答の状態.
   * 失敗の文言をサービスごとに決めるときに使う（決まった文言でよければ notify）.
   */
  def send(uid: UUID, m: StuiMessage, channel: Option[String] = None): IO[Either[LinkFailure, Int]] = {
    val body = Json.obj(
      "title" -> Option(m.title).filter(_.nonEmpty).map(_.take(300)).asJson,
      "text" -> m.text.take(StuiClient.MaxText).asJson,
      "url" -> Option(m.url).filter(_.nonEmpty).asJson,
      "channel" -> channel.asJson
    ).dropNullValues
    link.call(uid, Request[IO](Method.POST, link.api("/api/apps/notify")).withEntity(body))(r =>
      IO.pure(r.status.code)
    )
  }

  /** 送れたか（Sent）・送り直すか（Retry）・送り直しても無駄か（Skip. 理由）と、stui の応答の状態. */
  def notify(uid: UUID, m: StuiMessage, channel: Option[String] = None): IO[(OutboxResult, Option[Int])] =
    send(uid, m, channel).map {
      case Right(code) => (OutboxResult.Sent, Some(code))
      case Left(f) => StuiClient.outcome(f)
    }

  /** 投稿先に選べるチャンネル（参加している公開・非公開のもの. アーカイブしたものは除く. 名前の順）. */
  def channels(uid: UUID, timeout: FiniteDuration = 15.seconds): IO[Either[LinkFailure, List[StuiChannel]]] =
    link.call(uid, Request[IO](Method.GET, link.api("/api/channels")), timeout)(_.as[Json].map(j =>
      j.asArray.getOrElse(Vector.empty).toList.flatMap { x =>
        val h = x.hcursor
        for {
          id <- h.get[String]("id").toOption
          name <- h.get[String]("name").toOption
          kind <- h.get[String]("kind").toOption if kind == "public" || kind == "private"
          if !h.get[Boolean]("archived").getOrElse(false) && h.get[Boolean]("member").getOrElse(true)
        } yield StuiChannel(id, name, kind, h.get[String]("role").toOption.contains("admin"))
      }.sortBy(_.name.toLowerCase)
    ))

  /**
   * 本人の連携で、チャンネルに受信 Webhook を作る（チャンネルの管理者だけが作れる）. (受信 Webhook の ID, 送る URL).
   * 名前は「{username}: {name}」、投稿する名前は username. stui が返す URL（{stui の URL}/hooks/{トークン}）から /hooks/{トークン} だけを取り、
   * サーバーから呼ぶ stui の URL（internalUrl）に付ける（応答の URL のホストには送らない）.
   */
  def createHook(uid: UUID, channelId: String, name: String, username: String): IO[Either[String, (String, String)]] = {
    val body = Json.obj(
      "channelId" -> channelId.asJson,
      "name" -> s"$username: $name".take(100).asJson,
      "username" -> username.asJson,
      "iconUrl" -> Json.Null,
      "enabled" -> true.asJson
    )
    link.call(uid, Request[IO](Method.POST, link.api("/api/hooks/incoming")).withEntity(body))(_.as[Json].map { j =>
      (j.hcursor.downField("hook").get[String]("id").toOption, j.hcursor.get[String]("url").toOption).tupled
        .flatMap((id, url) =>
          StuiClient.hookPath.findFirstIn(url).map(p => id -> (link.cfg.internalUrl.stripSuffix("/") + p))
        )
    }).map {
      case Right(Some(x)) => Right(x)
      case Right(None) => Left("stui の応答が正しくありません")
      case Left(LinkFailure.NotConnected) => Left("stui と連携してください")
      case Left(LinkFailure.Expired) => Left("stui との連携が切れています（連携し直してください）")
      case Left(LinkFailure.Rejected(403)) => Left("受信 Webhook を作れるのは、チャンネルの管理者だけです")
      case Left(LinkFailure.Rejected(code)) => Left(s"stui に受信 Webhook を作れませんでした（HTTP $code）")
      case Left(LinkFailure.Unreachable(_)) => Left("stui に接続できませんでした")
    }
  }

  /** 作った受信 Webhook を消す（作った人の連携で. 消せなくても続ける）. */
  def deleteHook(uid: UUID, hookId: String): IO[Unit] =
    link.call(uid, Request[IO](Method.DELETE, link.api(s"/api/hooks/incoming/$hookId")), 10.seconds)(_ => IO.unit)
      .void.handleError(_ => ())
}

object StuiClient {

  /** 本文の長さの上限（stui のメッセージに収まるように）. */
  val MaxText = 2000

  /** 受信 Webhook の URL の形（{stui の URL}/hooks/{トークン}）. */
  private val hookRe = "^https?://[^/?#]+(/[^?#]*)?/hooks/[A-Za-z0-9_=-]+$".r

  private val hookPath = "/hooks/[A-Za-z0-9_=-]+$".r

  def isHookUrl(url: String): Boolean = hookRe.matches(url.trim)

  /** notify の失敗の決まった文言. */
  def outcome(f: LinkFailure): (OutboxResult, Option[Int]) = f match {
    case LinkFailure.NotConnected => (OutboxResult.Skip("stui と連携していません"), None)
    case LinkFailure.Expired => (OutboxResult.Skip("stui との連携が切れています（連携し直してください）"), Some(401))
    case LinkFailure.Rejected(403) =>
      (OutboxResult.Skip("このチャンネルには投稿できません（チャンネルを抜けたか、アーカイブされたかもしれません）"), Some(403))
    case LinkFailure.Rejected(404) => (OutboxResult.Skip("チャンネルが見つかりません"), Some(404))
    case LinkFailure.Rejected(code) => (OutboxResult.Retry(s"HTTP $code"), Some(code))
    case LinkFailure.Unreachable(e) => (OutboxResult.Retry(s"stui に接続できませんでした（${e.getClass.getSimpleName}）"), None)
  }

  /**
   * stui の受信 Webhook に送る（トークンは使わない. URL が鍵）. username は投稿する名前、icon は絵文字（":bell:" など. icon_emoji）.
   * http は送り先を確かめるクライアント（sbirds.net.NetGuard.client）か、連携先の stui を呼ぶクライアントを渡す.
   */
  def postHook(http: Client[IO],
               url: String,
               m: StuiMessage,
               username: String,
               icon: Option[String] = None,
               timeout: FiniteDuration = 15.seconds): IO[(OutboxResult, Option[Int])] =
    postHookText(http, url, m.markdown.take(MaxText + 400), username, icon, timeout)

  /** 受信 Webhook に送る本文（Slack の形. text は Markdown、username は投稿する名前、icon は絵文字）. 送信を自分で行うサービス向け. */
  def hookBody(text: String, username: String, icon: Option[String] = None): Json =
    Json.obj("text" -> text.asJson, "username" -> username.asJson, "icon_emoji" -> icon.asJson).dropNullValues

  /** postHook の本文（Markdown）を自分で作ったとき. text はそのまま送る. */
  def postHookText(http: Client[IO],
                   url: String,
                   text: String,
                   username: String,
                   icon: Option[String] = None,
                   timeout: FiniteDuration = 15.seconds): IO[(OutboxResult, Option[Int])] =
    Uri.fromString(url.trim) match {
      case Left(_) => IO.pure((OutboxResult.Skip("受信 Webhook の URL が正しくありません"), None))
      case Right(u) =>
        http.run(Request[IO](Method.POST, u).withEntity(hookBody(text, username, icon))).use(r =>
          IO.pure(r.status.code)
        )
          .timeout(timeout).attempt.flatMap {
            // 送り先を確かめるクライアントが断った（送り直しても同じ）
            case Left(r: NetGuard.Rejected) => Webhook.logRejected(r).as((OutboxResult.Skip(r.message), None))
            case other =>
              IO.pure(other match {
                case Right(code) if code >= 200 && code < 300 => (OutboxResult.Sent, Some(code))
                case Right(404) =>
                  (OutboxResult.Skip("stui の受信 Webhook が見つかりません（消されたかもしれません. URL を設定し直してください）"), Some(404))
                case Right(403) => (OutboxResult.Skip("このチャンネルには投稿できません（アーカイブされたかもしれません）"), Some(403))
                case Right(code) => (OutboxResult.Retry(s"HTTP $code"), Some(code))
                // 例外の文（内部のホスト名など）は残さない
                case Left(e) => (OutboxResult.Retry(s"stui に接続できませんでした（${e.getClass.getSimpleName}）"), None)
              })
          }
    }
}

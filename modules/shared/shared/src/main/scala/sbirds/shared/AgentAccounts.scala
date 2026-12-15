package sbirds.shared

import io.circe.Codec

import java.util.UUID

/**
 * エージェント専用アカウント（skakapo などの外部の AI エージェントが API キーで使う、ログインしないアカウント）.
 * 利用者の表の行で、sub を `agent:<uuid>` にして見分ける（メールは持たない. 同じメールの IdP の利用者に乗っ取られないため）.
 * OIDC・SCIM・開発用のログインはこの sub を作らない. 各サービスはログインでこの sub を断り、IdP との照らし合わせから外す.
 */
object AgentAccounts {

  val Prefix = "agent:"

  /** SQL の like で使う形（`sub like AgentAccounts.LikePattern`）. */
  val LikePattern: String = Prefix + "%"

  def isAgent(sub: String): Boolean = sub.startsWith(Prefix)

  /** 監査ログの経路（via）. 専用アカウントの操作は `agent-mcp`・`agent-api` にして、利用者の操作と見分ける. */
  def via(base: String, sub: String): String = if isAgent(sub) then s"agent-$base" else base

  /** 名前の確認（前後の空白を除いて1〜60文字・制御文字なし）. 確かめた名前か、エラーの文言. */
  def validName(raw: String): Either[String, String] = {
    val n = raw.trim
    if n.isEmpty || n.length > 60 then Left("名前は1〜60文字にしてください")
    else if n.exists(_.isControl) then Left("名前に制御文字は使えません")
    else Right(n)
  }

  /** キーの名前の確認（前後の空白を除いて1〜100文字・制御文字なし）. */
  def validKeyName(raw: String): Either[String, String] = {
    val n = raw.trim
    if n.isEmpty || n.length > 100 then Left("キーの名前は1〜100文字にしてください")
    else if n.exists(_.isControl) then Left("キーの名前に制御文字は使えません")
    else Right(n)
  }
}

/** 専用アカウントのキー（画面に出すのは先頭の prefix だけ. 権限はいつも参照のみ）. */
final case class AgentKeyDto(id: UUID,
                             name: String,
                             prefix: String,
                             createdAt: Timestamp,
                             expiresAt: Option[Timestamp],
                             lastUsedAt: Option[Timestamp]) derives Codec.AsObject

/** 専用アカウント（管理画面の一覧の 1 行）. */
final case class AgentAccountDto(id: UUID,
                                 name: String,
                                 disabled: Boolean,
                                 createdAt: Timestamp,
                                 keys: List[AgentKeyDto])
  derives Codec.AsObject

/** 発行したキー（key は今だけ返す. 保存するのはハッシュだけ）. */
final case class CreatedAgentKeyDto(key: String, info: AgentKeyDto) derives Codec.AsObject

final case class CreateAgentReq(name: String) derives Codec.AsObject

final case class UpdateAgentReq(name: Option[String] = None, disabled: Option[Boolean] = None) derives Codec.AsObject

/** expiresInDays: None・0 以下は期限なし（サービスが期限を必須にしていれば、その既定）. */
final case class CreateAgentKeyReq(name: String, expiresInDays: Option[Int] = None) derives Codec.AsObject

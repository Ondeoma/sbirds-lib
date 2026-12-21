package sbirds.links

import cats.effect.*

import java.util.UUID

/**
 * 利用者ごとに OAuth 2.0（認可コード + PKCE）で許可してもらう連携先（LinkRoutes が使う所）.
 * 兄弟のサービスは LinkClient、Google は GoogleLink.
 */
trait OAuthLink {

  def provider: String

  /** 連携を始める: state と PKCE の verifier を保存し、相手の許可の画面の URL を返す. */
  def authorizeUrl(uid: UUID, redirectUri: String, returnTo: String, loginHint: Option[String] = None): IO[String]

  /** 許可の画面からの戻り: state を取り出す（1回だけ. 期限切れなら None）. (ユーザー, verifier, 戻り先). */
  def takeState(state: String): IO[Option[(UUID, String, String)]]

  /** 認可コードをトークンに替えて保存する. */
  def exchange(uid: UUID,
               code: String,
               verifier: String,
               redirectUri: String,
               expectedSub: Option[String] = None): IO[LinkClient.Exchanged]

  /** 連携をやめる（相手のトークンも失効させる. 相手に届かなくても、こちらでは消す）. */
  def disconnect(uid: UUID): IO[Unit]
}

package sbirds.auth

import org.http4s.Uri

final case class OidcConfig(
  issuer: String,
  clientId: String,
  clientSecret: String,
  redirectUri: String,
  groupsClaim: String = "groups",
  scopes: List[String] = List("openid", "profile", "email"),
  /** ログインを許すグループ（空ならだれでも） */
  allowedGroups: Set[String] = Set.empty)

/**
 * emailVerified: ID トークンの email_verified（クレームがなければ None）. メールアドレスでの結び付けは Some(true) のときだけにする.
 * authTime: ID トークンの auth_time（IdP で本人が最後に認証した時刻. max_age を付けて求めたときの再認証の確かめに使う）.
 */
final case class Identity(sub: String,
                          email: Option[String],
                          name: String,
                          groups: List[String],
                          picture: Option[String] = None,
                          emailVerified: Option[Boolean] = None,
                          authTime: Option[java.time.Instant] = None)

/** IdP の設定（discovery）. idTokenAlgs は id_token_signing_alg_values_supported（空なら絞らない）. */
final case class ProviderMetadata(issuer: String,
                                  authorizationEndpoint: Uri,
                                  tokenEndpoint: Uri,
                                  jwksUri: Option[Uri],
                                  endSessionEndpoint: Option[Uri],
                                  idTokenAlgs: Set[String] = Set.empty)

/** IdP では本人と確かめられたが、このサービスを使わせない（理由を画面に出してよい）. */
final class LoginDenied(msg: String) extends RuntimeException(msg)

/**
 * ログインの結果. idToken はそのまま保存しない（署名付きの本人の証明なので）.
 * セッションに持つのは sessionClaims（アプリの一覧・アカウントの確かめに要る項目だけ. AppNames.fromStored で読む）.
 */
final case class LoginResult(identity: Identity, idToken: String) {
  def sessionClaims: String = AppNames.claimsOf(idToken)
}

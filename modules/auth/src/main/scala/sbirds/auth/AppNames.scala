package sbirds.auth

import io.circe.Json

/**
 * sbirds のアプリの表示名（sruru に登録したアプリケーションの名前. グループごとの上書きを反映済み）.
 * sruru は sbirds のクライアントの ID トークンに `sbirds_apps`（slug → 表示名）・`sbirds_app`（そのクライアント自身の表示名）・
 * `sbirds_logos`（slug → ロゴの URL）・`sbirds_app_logo`（自身のロゴの URL）を入れる.
 * ロゴは同じ Map に `_logo:<slug>`・`_logo:_self` のキーで入れる（画面の sbirds.web.AppNames が読む）.
 * アカウントの確認に使う iss・aud・sub も `_sso:iss`・`_sso:aud`・`_sso:sub` のキーで入れる.
 * 各サービスは、ログインのときに ID トークンから要る項目だけを抜き出して（claimsOf. LoginResult.sessionClaims）セッションに持ち、
 * fromStored で読んで /api/me で画面に渡す. ID トークンそのものは持たない.
 */
object AppNames {

  val AppsClaim = "sbirds_apps"
  val SelfClaim = "sbirds_app"
  val LogosClaim = "sbirds_logos"
  val SelfLogoClaim = "sbirds_app_logo"

  /** ロゴの URL のキーの頭（`_logo:stui`・`_logo:_self`） */
  val LogoPrefix = "_logo:"

  /** セッションに持つ項目（ID トークンのクレームのうち、これだけ）. */
  val StoredClaims: List[String] = List("iss", "aud", "sub", AppsClaim, SelfClaim, LogosClaim, SelfLogoClaim)

  /** ID トークンから、セッションに持つ項目だけを JSON にする（署名・メールアドレスなどは捨てる. 読めなければ "{}"）. */
  def claimsOf(idToken: String): String =
    IdToken.decodeClaims(idToken).toOption.flatMap(_.asObject).fold("{}")(o =>
      Json.fromFields(StoredClaims.flatMap(k => o(k).map(k -> _))).noSpaces
    )

  /** セッションに持った値から表示名を読む（claimsOf の JSON. 前の版が持った ID トークンそのものも読む）. */
  def fromStored(stored: String): Map[String, String] =
    if stored.trim.startsWith("{") then io.circe.parser.parse(stored).fold(_ => Map.empty, fromClaims)
    else fromIdToken(stored)

  /** ID トークン（JWT）から表示名を読む（読めなければ空）. self は SelfKey の名前で入れる. */
  def fromIdToken(idToken: String): Map[String, String] =
    IdToken.decodeClaims(idToken).toOption.fold(Map.empty[String, String])(fromClaims)

  def fromClaims(claims: Json): Map[String, String] = {
    val c = claims.hcursor
    val apps = c.downField(AppsClaim).as[Map[String, String]].getOrElse(Map.empty)
    val logos =
      c.downField(LogosClaim).as[Map[String, String]].getOrElse(Map.empty).map((k, v) => (LogoPrefix + k) -> v)
    // アカウントの確認（画面の sbirds.web.Sso）に使う、IdP・クライアント・自分の sub
    val aud = c.get[String]("aud").toOption.orElse(c.get[List[String]]("aud").toOption.flatMap(_.headOption))
    // 3 つがそろっているときだけ入れる
    val sso = (c.get[String]("iss").toOption, aud, c.get[String]("sub").toOption) match {
      case (Some(i), Some(a), Some(s)) if i.nonEmpty && a.nonEmpty && s.nonEmpty =>
        List(SsoIssuer -> i, SsoClient -> a, SsoSubject -> s)
      case _ => Nil
    }
    apps ++ logos ++ sso ++
      c.get[String](SelfClaim).toOption.filter(_.trim.nonEmpty).map(SelfKey -> _) ++
      c.get[String](SelfLogoClaim).toOption.filter(_.trim.nonEmpty).map((LogoPrefix + SelfKey) -> _)
  }

  /** IdP（iss）・クライアント（aud）・自分の sub のキー（画面の sbirds.web.Sso が読む） */
  val SsoIssuer = "_sso:iss"
  val SsoClient = "_sso:aud"
  val SsoSubject = "_sso:sub"

  /** そのサービス自身の表示名のキー */
  val SelfKey = "_self"

  /** セッションに持った値から、そのサービス自身の表示名（sruru に登録した名前）を読む. 無ければ fallback. */
  def selfName(stored: Option[String], fallback: String): String =
    stored.flatMap(fromStored(_).get(SelfKey)).map(_.trim).filter(_.nonEmpty).getOrElse(fallback)
}

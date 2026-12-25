package sbirds.auth

import io.circe.Json

import java.time.Instant

/**
 * IdP（sruru）のクレームのうち、サービスが利用者の行に写す値. ログイン（`IdToken`）と、変更の知らせ（`UserEventHandler.updated`）で同じ読み方をする.
 * クレームに無い値は None（知らせでは「今の値のまま」にする）. updatedAt は利用者の値が最後に変わった時刻
 * （sruru の picture は画像を変えても同じ URL なので、`IdpAvatar.bust` で版を付けるのに使う）.
 */
final case class IdpProfile(name: Option[String],
                            email: Option[String],
                            emailVerified: Option[Boolean],
                            picture: Option[String],
                            updatedAt: Option[Instant])

object IdpProfile {

  def of(claims: Json): IdpProfile = {
    val c = claims.hcursor
    def text(k: String): Option[String] = c.get[String](k).toOption.filter(_.nonEmpty)
    val email = text("email")
    IdpProfile(
      name = text("name").orElse(text("preferred_username")).orElse(email),
      email = email,
      // 文字列（"true"）で返す IdP もある
      emailVerified = c.get[Boolean]("email_verified").toOption
        .orElse(text("email_verified").map(_.equalsIgnoreCase("true"))),
      picture = text("picture"),
      updatedAt = c.get[Long]("updated_at").toOption.map(Instant.ofEpochSecond)
    )
  }
}

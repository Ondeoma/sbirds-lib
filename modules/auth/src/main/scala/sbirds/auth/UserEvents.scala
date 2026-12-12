package sbirds.auth

import cats.effect.*
import cats.syntax.all.*
import io.circe.Json

import java.time.Instant
import scala.concurrent.duration.*

/** IdP（sruru）からの、利用者の変更の知らせ（確かめた後の中身）. */
enum UserEvent {

  /** 使える人の値が変わった（IdP で止めていたなら、戻す合図にもなる）. claims は ID トークンと同じ作り方のクレーム. */
  case Updated(sub: String, claims: Json)

  /** 使えなくなった. reason は `UserEvents.Reasons` のどれか. */
  case Revoked(sub: String, reason: String)

  /** そのクライアントでの sub. */
  def sub: String
}

/**
 * 利用者の変更の知らせ（`user_update_token` の JWT）を確かめて `UserEvent` にする.
 * 確かめること: ヘッダーの typ（secevent+jwt）・iss（設定の issuer）・aud（自分の client_id）・exp（時計のずれを skew まで許す）・
 * events の種類（user-updated・user-revoked のどちらか 1 つ. 知らない種類は断る）・revoked の reason・署名
 * （`OidcClient` と同じ JWKS. 鍵が見つからなければ取り直す）.
 *
 * 同じ知らせが送り直されることがあるので、受け手（`UserEventHandler`）は何度呼ばれても同じ結果になるようにする.
 */
final class UserEvents(oidc: OidcClient,
                       clock: IO[Instant] = IO.realTimeInstant,
                       skew: FiniteDuration = UserEvents.DefaultSkew) {

  /**
   * Right: 確かめた知らせ. Left: 確かめられない（理由. 利用者には見せずログにだけ出す）.
   * IdP の設定・鍵を取れないとき（通信の失敗）は例外（受け手は 5xx を返し、IdP に送り直してもらう）.
   * 署名より先に中身を確かめる（形の誤ったトークンで、JWKS の取り直しを起こさせないため）.
   */
  def verify(jwt: String): IO[Either[String, UserEvent]] =
    clock.flatMap { now =>
      UserEvents.decode(jwt, oidc.config.issuer, oidc.config.clientId, now, skew) match {
        case l @ Left(_) => IO.pure(l)
        case Right(ev) => oidc.checkSignature(jwt).map(_.as(ev))
      }
    }
}

object UserEvents {

  /** 使える人の値の更新. */
  val UpdatedEvent = "urn:sbirds:event:user-updated"

  /** 使えなくなった. */
  val RevokedEvent = "urn:sbirds:event:user-revoked"

  /** 使えなくなった理由（無効化・アクセスを許すグループから外れた・同意の取り消し・削除）. */
  val Reasons: Set[String] = Set("disabled", "access_removed", "consent_revoked", "deleted")

  /** exp で許す時計のずれ. */
  val DefaultSkew: FiniteDuration = 60.seconds

  private val Typ = "secevent+jwt"

  /** 署名のほかの確かめ（ヘッダーの typ・iss・aud・exp・sub・events）. 署名は確かめないので、単独では使わない. */
  def decode(jwt: String,
             issuer: String,
             clientId: String,
             now: Instant,
             skew: FiniteDuration = DefaultSkew): Either[String, UserEvent] =
    for {
      header <- IdToken.decodeHeader(jwt)
      typ <- header.hcursor.get[String]("typ").leftMap(_ => "missing typ")
      // RFC 8417: application/ を付けた形も同じ意味
      _ <- Either.cond(typ.toLowerCase.stripPrefix("application/") == Typ, (), s"unexpected typ: $typ")
      claims <- IdToken.decodeClaims(jwt)
      c = claims.hcursor
      iss <- c.get[String]("iss").leftMap(_ => "missing iss")
      _ <- Either.cond(iss.stripSuffix("/") == issuer.stripSuffix("/"), (), s"issuer mismatch: $iss")
      aud <- c.downField("aud").focus.toRight("missing aud").flatMap { j =>
        j.asString.map(List(_)).orElse(j.asArray.map(_.toList.flatMap(_.asString))).toRight("invalid aud")
      }
      _ <- Either.cond(aud.contains(clientId), (), "audience mismatch")
      exp <- c.get[Long]("exp").leftMap(_ => "missing exp")
      _ <- Either.cond(Instant.ofEpochSecond(exp).plusSeconds(skew.toSeconds).isAfter(now), (), "token expired")
      sub <- c.get[String]("sub").toOption.filter(_.nonEmpty).toRight("missing sub")
      events <- c.downField("events").focus.flatMap(_.asObject).toRight("missing events")
      ev <- events.toList match {
        case List((UpdatedEvent, _)) =>
          Right(UserEvent.Updated(sub, c.downField("claims").focus.filter(_.isObject).getOrElse(Json.obj())))
        case List((RevokedEvent, body)) =>
          body.hcursor.get[String]("reason").leftMap(_ => "missing reason").flatMap { r =>
            Either.cond(Reasons.contains(r), UserEvent.Revoked(sub, r), s"unknown reason: $r")
          }
        case List((other, _)) => Left(s"unknown event: $other")
        case Nil => Left("no event")
        case many => Left(s"multiple events: ${many.map(_._1).mkString(", ")}")
      }
    } yield ev
}

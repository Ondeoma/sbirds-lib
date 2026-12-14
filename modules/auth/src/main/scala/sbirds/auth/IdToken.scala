package sbirds.auth

import cats.syntax.all.*
import io.circe.Json
import io.circe.parser.parse

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64

/** ID トークン（JWT）の読み取りと検証. */
object IdToken {
  private val dec = Base64.getUrlDecoder

  private def part(jwt: String, i: Int): Either[String, Json] =
    jwt.split('.').lift(i).toRight("malformed id_token").flatMap { p =>
      Either.catchNonFatal(new String(dec.decode(p), StandardCharsets.UTF_8)).leftMap(_ => "invalid base64 in id_token")
        .flatMap(parse(_).leftMap(e => s"invalid json in id_token: ${e.getMessage}"))
    }

  def decodeHeader(jwt: String): Either[String, Json] = part(jwt, 0)
  def decodeClaims(jwt: String): Either[String, Json] = part(jwt, 1)

  def validate(claims: Json,
               issuer: String,
               cfg: OidcConfig,
               expectedNonce: String,
               now: Instant): Either[String, Identity] = {
    val c = claims.hcursor
    for {
      iss <- c.get[String]("iss").leftMap(_ => "missing iss")
      _ <- Either.cond(iss == issuer, (), s"issuer mismatch: $iss")
      aud <- c.downField("aud").focus.toRight("missing aud").flatMap { j =>
        j.asString.map(List(_)).orElse(j.asArray.map(_.toList.flatMap(_.asString))).toRight("invalid aud")
      }
      _ <- Either.cond(aud.contains(cfg.clientId), (), "audience mismatch")
      // 複数の aud があるときは、azp が自分であること（OIDC Core 3.1.3.7）
      _ <- Either.cond(aud.size == 1 || c.get[String]("azp").toOption.contains(cfg.clientId), (), "azp mismatch")
      exp <- c.get[Long]("exp").leftMap(_ => "missing exp")
      _ <- Either.cond(Instant.ofEpochSecond(exp).plusSeconds(60).isAfter(now), (), "id_token expired")
      non <- c.get[String]("nonce").leftMap(_ => "missing nonce")
      _ <- Either.cond(Crypto.constantTimeEquals(non, expectedNonce), (), "nonce mismatch")
      sub <- c.get[String]("sub").leftMap(_ => "missing sub")
    } yield {
      val email = c.get[String]("email").toOption
      val name = c.get[String]("name").toOption.filter(_.nonEmpty)
        .orElse(c.get[String]("preferred_username").toOption)
        .orElse(email)
        .getOrElse(sub)
      val groups = c.downField(cfg.groupsClaim).as[List[String]].getOrElse(Nil)
      // 文字列（"true"）で返す IdP もある
      val verified = c.get[Boolean]("email_verified").toOption
        .orElse(c.get[String]("email_verified").toOption.map(_.equalsIgnoreCase("true")))
      val authTime = c.get[Long]("auth_time").toOption.map(java.time.Instant.ofEpochSecond)
      Identity(sub, email, name, groups, c.get[String]("picture").toOption, verified, authTime)
    }
  }
}

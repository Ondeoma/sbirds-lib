package sbirds.auth

import cats.syntax.all.*
import io.circe.Json

import java.nio.charset.StandardCharsets
import java.security.PublicKey

/**
 * id_token の署名の検証. 公開鍵の方式（JwsAlg の一覧. ML-DSA を含む）は Jose.verify に任せ、
 * HS256/384/512 だけはクライアントシークレットを鍵にしてここで確かめる（OIDC Core 10.1）.
 */
object Jws {

  /** JWK の公開鍵（Jose.publicKey と同じ）. */
  def publicKey(jwk: Json): Either[String, PublicKey] = Jose.publicKey(jwk)

  /**
   * 署名を検証する. alg が none のトークンは受け付けない.
   * allowed が空でなければ、その中の alg だけを受け付ける（IdP の id_token_signing_alg_values_supported など）.
   */
  def verify(jwt: String,
             jwks: List[Json],
             clientSecret: String,
             allowed: Set[String] = Set.empty): Either[String, Unit] =
    jwt.split('.') match {
      case Array(h, p, s) =>
        for {
          header <- IdToken.decodeHeader(jwt)
          alg <- header.hcursor.get[String]("alg").leftMap(_ => "id_token without alg")
          _ <- Either.cond(allowed.isEmpty || allowed.contains(alg), (), s"id_token alg not allowed: $alg")
          _ <- alg match {
            case "HS256" | "HS384" | "HS512" =>
              for {
                sig <- Either.catchNonFatal(java.util.Base64.getUrlDecoder.decode(s))
                  .leftMap(_ => "invalid signature encoding")
                mac = javax.crypto.Mac.getInstance("Hmac" + alg.replace("HS", "SHA"))
                _ = mac.init(new javax.crypto.spec.SecretKeySpec(
                  clientSecret.getBytes(StandardCharsets.UTF_8),
                  mac.getAlgorithm
                ))
                _ <- Either.cond(
                  java.security.MessageDigest.isEqual(mac.doFinal(s"$h.$p".getBytes(StandardCharsets.US_ASCII)), sig),
                  (),
                  "invalid id_token signature"
                )
              } yield ()
            case _ =>
              Jose.verify(jwt, jwks, allowed).void.leftMap {
                case e if e.startsWith("unsupported alg") => s"unsupported id_token alg: $alg"
                case "invalid signature" => "invalid id_token signature"
                case e if e.startsWith("no matching key") => e.replace("no matching key", "no matching key in jwks")
                case e => e
              }
          }
        } yield ()
      case _ => Left("malformed id_token")
    }
}

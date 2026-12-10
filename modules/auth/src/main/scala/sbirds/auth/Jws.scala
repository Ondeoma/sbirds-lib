package sbirds.auth

import cats.syntax.all.*
import io.circe.Json

import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.spec.{ECGenParameterSpec, ECParameterSpec, ECPoint, ECPublicKeySpec, RSAPublicKeySpec}
import java.security.{AlgorithmParameters, KeyFactory, PublicKey, Signature}
import java.util.Base64

/** JWS の署名の検証（RS256/384/512・ES256/384/512・HS256/384/512）. 鍵は JWKS（JSON Web Key Set）. */
object Jws {
  private val dec = Base64.getUrlDecoder

  private def bigInt(s: String): BigInteger = new BigInteger(1, dec.decode(s))

  /** JWK の公開鍵. */
  def publicKey(jwk: Json): Either[String, PublicKey] = {
    val c = jwk.hcursor
    c.get[String]("kty").leftMap(_ => "jwk without kty").flatMap {
      case "RSA" =>
        (c.get[String]("n"), c.get[String]("e")).tupled.leftMap(_ => "invalid RSA jwk").flatMap {
          (n, e) =>
            Either.catchNonFatal(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(
              bigInt(n),
              bigInt(e)
            ))).leftMap(_.getMessage)
        }
      case "EC" =>
        (c.get[String]("crv"), c.get[String]("x"), c.get[String]("y")).tupled.leftMap(_ => "invalid EC jwk").flatMap {
          (crv, x, y) =>
            {
              val name = crv match {
                case "P-256" => "secp256r1"
                case "P-384" => "secp384r1"
                case "P-521" => "secp521r1"
                case other => other
              }
              Either.catchNonFatal {
                val params = AlgorithmParameters.getInstance("EC")
                params.init(new ECGenParameterSpec(name))
                val spec = params.getParameterSpec(classOf[ECParameterSpec])
                KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(
                  new ECPoint(bigInt(x), bigInt(y)),
                  spec
                ))
              }.leftMap(_.getMessage)
            }
        }
      case other => Left(s"unsupported jwk kty: $other")
    }
  }

  private def javaAlg(alg: String): Option[String] = alg match {
    case "RS256" => Some("SHA256withRSA")
    case "RS384" => Some("SHA384withRSA")
    case "RS512" => Some("SHA512withRSA")
    // JWS の ECDSA の署名は r||s をそのまま並べた形（P1363）
    case "ES256" => Some("SHA256withECDSAinP1363Format")
    case "ES384" => Some("SHA384withECDSAinP1363Format")
    case "ES512" => Some("SHA512withECDSAinP1363Format")
    case _ => None
  }

  /**
   * 署名を検証する. alg が none のトークンは受け付けない.
   * HS* はクライアントシークレットを鍵にする（OIDC Core 10.1）.
   * allowed が空でなければ、その中の alg だけを受け付ける（IdP の id_token_signing_alg_values_supported など）.
   */
  def verify(jwt: String,
             jwks: List[Json],
             clientSecret: String,
             allowed: Set[String] = Set.empty): Either[String, Unit] =
    jwt.split('.') match {
      case Array(h, p, s) =>
        val input = s"$h.$p".getBytes(StandardCharsets.US_ASCII)
        for {
          header <- IdToken.decodeHeader(jwt)
          alg <- header.hcursor.get[String]("alg").leftMap(_ => "id_token without alg")
          _ <- Either.cond(allowed.isEmpty || allowed.contains(alg), (), s"id_token alg not allowed: $alg")
          sig <- Either.catchNonFatal(dec.decode(s)).leftMap(_ => "invalid signature encoding")
          _ <- alg match {
            case "HS256" | "HS384" | "HS512" =>
              val mac = javax.crypto.Mac.getInstance("Hmac" + alg.replace("HS", "SHA"))
              mac.init(new javax.crypto.spec.SecretKeySpec(
                clientSecret.getBytes(StandardCharsets.UTF_8),
                mac.getAlgorithm
              ))
              Either.cond(
                java.security.MessageDigest.isEqual(mac.doFinal(input), sig),
                (),
                "invalid id_token signature"
              )
            case other =>
              for {
                ja <- javaAlg(other).toRight(s"unsupported id_token alg: $other")
                kid = header.hcursor.get[String]("kid").toOption
                kty = if other.startsWith("RS") then "RSA" else "EC"
                candidates = jwks.filter { k =>
                  val kc = k.hcursor
                  kc.get[String]("kty").toOption.contains(kty) &&
                  kc.get[String]("use").toOption.forall(_ == "sig") &&
                  kid.forall(id => kc.get[String]("kid").toOption.contains(id))
                }
                _ <- Either.cond(candidates.nonEmpty, (), s"no matching key in jwks (kid=${kid.getOrElse("-")})")
                ok = candidates.exists { k =>
                  publicKey(k).toOption.exists { pk =>
                    scala.util.Try {
                      val v = Signature.getInstance(ja)
                      v.initVerify(pk)
                      v.update(input)
                      v.verify(sig)
                    }.getOrElse(false)
                  }
                }
                _ <- Either.cond(ok, (), "invalid id_token signature")
              } yield ()
          }
        } yield ()
      case _ => Left("malformed id_token")
    }
}

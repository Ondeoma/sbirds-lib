package sbirds.auth

import cats.syntax.all.*
import io.circe.Json
import io.circe.parser.parse
import io.circe.syntax.*

import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.*
import java.security.interfaces.{ECPublicKey, RSAPublicKey}
import java.security.spec.*
import java.util.Base64

/**
 * JWS の方式. 方式を足すときはここだけを直す（暗号の機敏性. 相手が新しい方式に対応したら一覧に足して切り替える）.
 * kty は JWK の鍵の種類、javaAlg は JDK の Signature の名前.
 * ML-DSA（FIPS 204. 量子耐性）は JOSE の下書き（draft-ietf-cose-dilithium）の形: alg は ML-DSA-44/65/87、JWK は kty AKP と pub（鍵そのもの）.
 */
enum JwsAlg(val name: String, val kty: String, val javaAlg: String) {
  case RS256 extends JwsAlg("RS256", "RSA", "SHA256withRSA")
  case RS384 extends JwsAlg("RS384", "RSA", "SHA384withRSA")
  case RS512 extends JwsAlg("RS512", "RSA", "SHA512withRSA")
  // JWS の ECDSA の署名は r||s をそのまま並べた形（P1363）
  case ES256 extends JwsAlg("ES256", "EC", "SHA256withECDSAinP1363Format")
  case ES384 extends JwsAlg("ES384", "EC", "SHA384withECDSAinP1363Format")
  case ES512 extends JwsAlg("ES512", "EC", "SHA512withECDSAinP1363Format")
  case EdDSA extends JwsAlg("EdDSA", "OKP", "Ed25519")
  case MlDsa44 extends JwsAlg("ML-DSA-44", "AKP", "ML-DSA")
  case MlDsa65 extends JwsAlg("ML-DSA-65", "AKP", "ML-DSA")
  case MlDsa87 extends JwsAlg("ML-DSA-87", "AKP", "ML-DSA")

  /** 量子耐性のある方式か. */
  def postQuantum: Boolean = kty == "AKP"
}

object JwsAlg {
  def parse(name: String): Option[JwsAlg] = values.find(_.name == name)
}

/**
 * JWS（JWT）の署名・検証と、JWK の読み書き. 方式は JwsAlg の一覧から選ぶ（none・HS* は扱わない. HS* は Jws.verify）.
 * IdP（sruru）が署名し、各サービス（OidcClient・UserEvents）が確かめる.
 */
object Jose {
  private val enc = Base64.getUrlEncoder.withoutPadding
  private val dec = Base64.getUrlDecoder

  private def big(s: String): BigInteger = new BigInteger(1, dec.decode(s))

  /** 符号なしで、長さ n にそろえた big-endian（EC の座標）. */
  private def fixed(b: BigInteger, n: Int): String = {
    val raw = b.toByteArray.dropWhile(_ == 0)
    enc.encodeToString(Array.fill[Byte](n - raw.length)(0) ++ raw)
  }

  private def unsigned(b: BigInteger): String = enc.encodeToString(b.toByteArray.dropWhile(_ == 0))

  private def curve(alg: JwsAlg): (String, String, Int) = alg match {
    case JwsAlg.ES384 => ("P-384", "secp384r1", 48)
    case JwsAlg.ES512 => ("P-521", "secp521r1", 66)
    case _ => ("P-256", "secp256r1", 32)
  }

  /**
   * SPKI（X.509 の公開鍵）の先頭（アルゴリズムの識別子と BIT STRING の頭）. 鍵そのもの（JWK の x・pub）に付け外しする.
   * 長さはパラメータごとに決まっているので、1 つ作った鍵から取る.
   */
  private lazy val spkiPrefix: Map[JwsAlg, Array[Byte]] =
    (JwsAlg.EdDSA :: JwsAlg.values.filter(_.postQuantum).toList).map { a =>
      val pk = generate(a).getPublic
      a -> pk.getEncoded.take(pk.getEncoded.length - rawLength(a))
    }.toMap

  private def rawLength(alg: JwsAlg): Int = alg match {
    case JwsAlg.EdDSA => 32
    case JwsAlg.MlDsa44 => 1312
    case JwsAlg.MlDsa65 => 1952
    case _ => 2592
  }

  // ------------------------------------------------------------------ 鍵

  /** 鍵を作る（RSA は 2048 ビット）. */
  def generate(alg: JwsAlg): KeyPair = alg.kty match {
    case "RSA" =>
      val g = KeyPairGenerator.getInstance("RSA")
      g.initialize(2048)
      g.generateKeyPair()
    case "EC" =>
      val g = KeyPairGenerator.getInstance("EC")
      g.initialize(new ECGenParameterSpec(curve(alg)._2))
      g.generateKeyPair()
    case "OKP" => KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    case _ => KeyPairGenerator.getInstance(alg.name).generateKeyPair()
  }

  /** 公開鍵の JWK（use は sig. alg を必ず入れる）. */
  def publicJwk(kid: String, alg: JwsAlg, pk: PublicKey): Json = {
    val head = Json.obj("kty" -> alg.kty.asJson, "kid" -> kid.asJson, "use" -> "sig".asJson, "alg" -> alg.name.asJson)
    val raw = (pk, alg.kty) match {
      case (r: RSAPublicKey, "RSA") =>
        Json.obj("n" -> unsigned(r.getModulus).asJson, "e" -> unsigned(r.getPublicExponent).asJson)
      case (e: ECPublicKey, "EC") =>
        val (crv, _, n) = curve(alg)
        Json.obj(
          "crv" -> crv.asJson,
          "x" -> fixed(e.getW.getAffineX, n).asJson,
          "y" -> fixed(e.getW.getAffineY, n).asJson
        )
      case (_, "OKP") => Json.obj("crv" -> "Ed25519".asJson, "x" -> enc.encodeToString(rawOf(alg, pk)).asJson)
      case (_, "AKP") => Json.obj("pub" -> enc.encodeToString(rawOf(alg, pk)).asJson)
      case _ => throw new IllegalArgumentException(s"鍵の種類が方式と合いません: ${pk.getAlgorithm} / ${alg.name}")
    }
    head.deepMerge(raw)
  }

  private def rawOf(alg: JwsAlg, pk: PublicKey): Array[Byte] = {
    val e = pk.getEncoded
    if !e.startsWith(spkiPrefix(alg)) then throw new IllegalArgumentException(s"鍵が方式と合いません: ${alg.name}")
    e.drop(spkiPrefix(alg).length)
  }

  /** JWK の公開鍵. alg は JWK の alg（無ければ、header の alg から決める）. */
  def publicKey(jwk: Json, alg: Option[JwsAlg] = None): Either[String, PublicKey] = {
    val c = jwk.hcursor
    val jwkAlg = c.get[String]("alg").toOption.flatMap(JwsAlg.parse).orElse(alg)
    c.get[String]("kty").leftMap(_ => "jwk without kty").flatMap {
      case "RSA" =>
        (c.get[String]("n"), c.get[String]("e")).tupled.leftMap(_ => "invalid RSA jwk").flatMap((n, e) =>
          Either.catchNonFatal(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(big(n), big(e))))
            .leftMap(_.getMessage)
        )
      case "EC" =>
        (c.get[String]("crv"), c.get[String]("x"), c.get[String]("y")).tupled.leftMap(_ => "invalid EC jwk").flatMap {
          (crv, x, y) =>
            val name = crv match {
              case "P-256" => "secp256r1"
              case "P-384" => "secp384r1"
              case "P-521" => "secp521r1"
              case other => other
            }
            Either.catchNonFatal {
              val params = AlgorithmParameters.getInstance("EC")
              params.init(new ECGenParameterSpec(name))
              KeyFactory.getInstance("EC").generatePublic(
                new ECPublicKeySpec(new ECPoint(big(x), big(y)), params.getParameterSpec(classOf[ECParameterSpec]))
              )
            }.leftMap(_.getMessage)
        }
      case "OKP" =>
        (c.get[String]("crv"), c.get[String]("x")).tupled.leftMap(_ => "invalid OKP jwk").flatMap {
          case ("Ed25519", x) => fromRaw(JwsAlg.EdDSA, "Ed25519", x)
          case (crv, _) => Left(s"unsupported OKP crv: $crv")
        }
      case "AKP" =>
        for {
          a <- jwkAlg.filter(_.postQuantum).toRight("AKP jwk without a known alg")
          pub <- c.get[String]("pub").leftMap(_ => "invalid AKP jwk")
          pk <- fromRaw(a, "ML-DSA", pub)
        } yield pk
      case other => Left(s"unsupported jwk kty: $other")
    }
  }

  private def fromRaw(alg: JwsAlg, keyAlg: String, b64: String): Either[String, PublicKey] =
    Either.catchNonFatal {
      val raw = dec.decode(b64)
      if raw.length != rawLength(alg) then throw new IllegalArgumentException(s"鍵の長さが違います: ${raw.length}")
      KeyFactory.getInstance(keyAlg).generatePublic(new X509EncodedKeySpec(spkiPrefix(alg) ++ raw))
    }.leftMap(_.getMessage)

  /** 秘密鍵を保存する形（PKCS#8 の DER を base64）. */
  def encodePrivate(k: PrivateKey): String = Base64.getEncoder.encodeToString(k.getEncoded)

  def decodePrivate(alg: JwsAlg, s: String): PrivateKey = {
    val keyAlg = alg.kty match {
      case "RSA" => "RSA"
      case "EC" => "EC"
      case "OKP" => "Ed25519"
      case _ => "ML-DSA"
    }
    KeyFactory.getInstance(keyAlg).generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder.decode(s)))
  }

  // ------------------------------------------------------------------ JWS

  /** JWT に署名する（typ は既定で JWT）. */
  def sign(alg: JwsAlg, kid: String, key: PrivateKey, claims: Json, typ: String = "JWT"): String = {
    val header = Json.obj("alg" -> alg.name.asJson, "kid" -> kid.asJson, "typ" -> typ.asJson)
    val input = enc.encodeToString(header.noSpaces.getBytes(StandardCharsets.UTF_8)) + "." +
      enc.encodeToString(claims.dropNullValues.noSpaces.getBytes(StandardCharsets.UTF_8))
    val s = Signature.getInstance(alg.javaAlg)
    s.initSign(key)
    s.update(input.getBytes(StandardCharsets.US_ASCII))
    input + "." + enc.encodeToString(s.sign())
  }

  private def part(jwt: String, i: Int): Either[String, Json] =
    jwt.split('.').lift(i).toRight("malformed jwt").flatMap { p =>
      Either.catchNonFatal(new String(dec.decode(p), StandardCharsets.UTF_8)).leftMap(_ => "invalid base64 in jwt")
        .flatMap(parse(_).leftMap(e => s"invalid json in jwt: ${e.getMessage}"))
    }

  def header(jwt: String): Either[String, Json] = part(jwt, 0)
  def claims(jwt: String): Either[String, Json] = part(jwt, 1)

  /**
   * 署名を検証して中身を返す. none・HS*・一覧に無い方式は受け付けない.
   * allowed が空でなければ、その中の方式だけを受け付ける（IdP の id_token_signing_alg_values_supported など）.
   * 鍵は、kty が方式と同じで、JWK に alg があれば同じ、header に kid があれば JWK の kid と同じもの（JWK に kid が無ければ候補）.
   */
  def verify(jwt: String, keys: List[Json], allowed: Set[String] = Set.empty): Either[String, Json] =
    jwt.split('.') match {
      case Array(h, p, s) =>
        val input = s"$h.$p".getBytes(StandardCharsets.US_ASCII)
        for {
          hd <- header(jwt)
          name <- hd.hcursor.get[String]("alg").leftMap(_ => "jwt without alg")
          _ <- Either.cond(allowed.isEmpty || allowed.contains(name), (), s"jwt alg not allowed: $name")
          alg <- JwsAlg.parse(name).toRight(s"unsupported alg: $name")
          sig <- Either.catchNonFatal(dec.decode(s)).leftMap(_ => "invalid signature encoding")
          kid = hd.hcursor.get[String]("kid").toOption
          candidates = keys.filter { k =>
            val kc = k.hcursor
            kc.get[String]("kty").toOption.contains(alg.kty) && kc.get[String]("use").toOption.forall(_ == "sig") &&
            kc.get[String]("alg").toOption.forall(_ == alg.name) &&
            kid.forall(id => kc.get[String]("kid").toOption.forall(_ == id))
          }
          _ <- Either.cond(candidates.nonEmpty, (), s"no matching key (kid=${kid.getOrElse("-")})")
          ok = candidates.exists(k => publicKey(k, Some(alg)).toOption.exists(pk => check(alg, pk, input, sig)))
          _ <- Either.cond(ok, (), "invalid signature")
          c <- claims(jwt)
        } yield c
      case _ => Left("malformed jwt")
    }

  /** 公開鍵で検証する（JWKS ではなく、登録した証明書の鍵など）. 方式は header の alg（鍵の種類と合うもの）. */
  def verifyWith(jwt: String, pk: PublicKey, allowed: Set[String] = Set.empty): Either[String, Json] =
    header(jwt).flatMap(_.hcursor.get[String]("alg").leftMap(_ => "jwt without alg")).flatMap { name =>
      JwsAlg.parse(name).toRight(s"unsupported alg: $name").flatMap(alg =>
        Either.catchNonFatal(publicJwk("", alg, pk).mapObject(_.remove("kid"))).leftMap(_.getMessage)
          .flatMap(jwk => verify(jwt, List(jwk), allowed))
      )
    }

  private def check(alg: JwsAlg, pk: PublicKey, input: Array[Byte], sig: Array[Byte]): Boolean =
    scala.util.Try {
      val v = Signature.getInstance(alg.javaAlg)
      v.initVerify(pk)
      v.update(input)
      v.verify(sig)
    }.getOrElse(false)
}

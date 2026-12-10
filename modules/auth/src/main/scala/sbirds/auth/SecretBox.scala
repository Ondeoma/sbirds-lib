package sbirds.auth

import java.nio.charset.StandardCharsets
import java.security.{MessageDigest, SecureRandom}
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.{GCMParameterSpec, SecretKeySpec}

/**
 * 秘密の値（SCM のトークン、外部サービスの OAuth トークン）の暗号化。APP_SECRET から鍵を作る（AES-256-GCM）。
 * salt はサービスごとの値（例: "skea-secret-box:"）。変えると保存済みの値を復号できなくなる。
 * 鍵は SHA-256(salt + secret) の 1 回なので、secret は推測できない長い乱数にする（SecretBox.checkSecret で確かめられる）。
 */
class SecretBox(secret: String, salt: String) {
  private val key = new SecretKeySpec(
    MessageDigest.getInstance("SHA-256").digest((salt + secret).getBytes(StandardCharsets.UTF_8)),
    "AES"
  )
  private val rnd = new SecureRandom()

  /** "v1:" + base64(iv + 暗号文) */
  def encrypt(plain: String): String = {
    val iv = new Array[Byte](12)
    rnd.nextBytes(iv)
    val c = Cipher.getInstance("AES/GCM/NoPadding")
    c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv))
    val out = c.doFinal(plain.getBytes(StandardCharsets.UTF_8))
    "v1:" + Base64.getEncoder.encodeToString(iv ++ out)
  }

  def decrypt(enc: String): Option[String] =
    scala.util.Try {
      val raw = Base64.getDecoder.decode(enc.stripPrefix("v1:"))
      val c = Cipher.getInstance("AES/GCM/NoPadding")
      c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, raw.take(12)))
      new String(c.doFinal(raw.drop(12)), StandardCharsets.UTF_8)
    }.toOption
}

object SecretBox {

  /** APP_SECRET などの秘密の最低の長さ（文字）。 */
  val MinSecretLength: Int = 32

  /** 鍵の元にしてよい長さか。短ければ Left（設定の誤りの文言）。各サービスの設定の読み取りで使う。 */
  def checkSecret(secret: String, name: String = "APP_SECRET"): Either[String, String] =
    Either.cond(
      secret.length >= MinSecretLength,
      secret,
      s"$name は ${MinSecretLength} 文字以上の乱数にしてください（openssl rand -base64 48 など）"
    )
}

package sbirds.auth

import java.nio.charset.StandardCharsets.UTF_8
import java.security.{MessageDigest, SecureRandom}
import java.util.Base64
import javax.crypto.{Cipher, Mac}
import javax.crypto.spec.{GCMParameterSpec, SecretKeySpec}
import scala.util.Try

/**
 * 秘密の値（連携のトークン・Webhook の秘密・外部サービスの資格情報など）を、DB に暗号化して持つ（AES-256-GCM）.
 *
 * 書くのは v2: `v2:<鍵の ID>:` + base64(iv 12 バイト + 暗号文 + タグ).
 *  - 鍵: HKDF-SHA256（ikm = secret、salt = サービスごとの salt、info = `sbirds-secret-box/v2`）.
 *  - 鍵の ID: 鍵から作る 8 文字の指紋（secret は分からない）. 読むときに鍵を選ぶのに使う.
 *  - AAD: 呼ぶ側が渡す文脈（`SecretBox.context(表, 列, 行の鍵)`）. 別の行・列に写した暗号文は開けない.
 *
 * 読むときは、書き直すまでの間、前の形式も読む:
 *  - v1: `v1:` + base64(iv + 暗号文)、鍵は SHA-256(salt + secret) の 1 回、AAD なし.
 *  - 接頭辞なし: v1 から接頭辞を外したもの. AAD なし、または文脈を AAD にしたもの（skiwi の前の形）.
 *
 * secret は 32 文字以上の乱数（`SecretBox.checkSecret`）. previous は前の secret（`APP_SECRET_PREVIOUS`）で、読むときだけ使う.
 * secret を入れ替えるときは、新しい値を secret に、前の値を previous に入れて起動し、`SecretRewrap` で書き直してから previous を外す.
 * salt はサービスごとの値（例: "skea-secret-box:"）. 変えると保存済みの値を開けなくなる.
 */
final class SecretBox(secret: String, salt: String, previous: List[String] = Nil) {
  import SecretBox.*

  private val secrets: List[String] = (secret :: previous.map(_.trim)).filter(_.nonEmpty).distinct
  require(secrets.headOption.contains(secret), "SecretBox: secret が空です")

  private val v2: List[(String, SecretKeySpec)] = secrets.map { s =>
    val k = hkdf(s.getBytes(UTF_8), salt.getBytes(UTF_8), Info)
    keyId(k) -> new SecretKeySpec(k, "AES")
  }
  private val v1: List[SecretKeySpec] = secrets.map(s => new SecretKeySpec(sha256((salt + s).getBytes(UTF_8)), "AES"))
  private val (currentId, currentKey) = v2.head
  private val rnd = new SecureRandom()

  /** 今の鍵の v2 の値の頭（`v2:<鍵の ID>:`）. これで始まる値は書き直さなくてよい. */
  val currentPrefix: String = s"v2:$currentId:"

  /** 今の鍵の v2 で暗号化する. context は `SecretBox.context(表, 列, 行の鍵)`（読むときも同じ値を渡す）. */
  def encrypt(plain: String, context: String): String = {
    val iv = new Array[Byte](IvBytes)
    rnd.nextBytes(iv)
    currentPrefix + b64.encodeToString(iv ++ seal(currentKey, iv, plain.getBytes(UTF_8), Some(context)))
  }

  /** 開く（v2・v1・接頭辞なしのどれでも）. 鍵・文脈が合わない、形が壊れているなら None. */
  def decrypt(enc: String, context: String): Option[String] =
    if enc.startsWith("v2:") then {
      enc.drop(3).split(":", 2) match {
        case Array(id, body) => v2.collectFirst { case (`id`, k) => k }.flatMap(k => open(k, body, Some(context)))
        case _ => None
      }
    } else {
      val body = enc.stripPrefix("v1:")
      // 前の形: AAD なし（lib の v1・sruru）を先に試し、接頭辞が無ければ文脈を AAD にしたもの（skiwi）も試す
      val aads = if enc.startsWith("v1:") then List(None) else List(None, Some(context))
      aads.iterator.flatMap(a => v1.iterator.flatMap(k => open(k, body, a))).nextOption()
    }

  /**
   * 暗号文の列を開く. 暗号文が無ければ平文の列の値（前の版の列. 起動のときに移す前の行）. 開けなければ None.
   * 平文の列から暗号文の列に移している間の読み方.
   */
  def reveal(enc: Option[String], plain: Option[String], context: String): Option[String] =
    enc.fold(plain)(decrypt(_, context))

  /** 今の鍵の v2 に書き直すべき値か（前の形式・前の鍵の値）. */
  def needsRewrite(enc: String): Boolean = !enc.startsWith(currentPrefix)

  /** 今の鍵の v2 に書き直した値（開けなければ None）. */
  def rewrite(enc: String, context: String): Option[String] = decrypt(enc, context).map(encrypt(_, context))

  private def seal(key: SecretKeySpec, iv: Array[Byte], data: Array[Byte], aad: Option[String]): Array[Byte] = {
    val c = Cipher.getInstance(Transform)
    c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TagBits, iv))
    aad.foreach(a => c.updateAAD(a.getBytes(UTF_8)))
    c.doFinal(data)
  }

  private def open(key: SecretKeySpec, body: String, aad: Option[String]): Option[String] =
    Try {
      val raw = Base64.getDecoder.decode(body)
      val c = Cipher.getInstance(Transform)
      c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TagBits, raw.take(IvBytes)))
      aad.foreach(a => c.updateAAD(a.getBytes(UTF_8)))
      new String(c.doFinal(raw.drop(IvBytes)), UTF_8)
    }.toOption
}

object SecretBox {

  /** APP_SECRET などの秘密の最低の長さ（文字）. */
  val MinSecretLength: Int = 32

  private val Transform = "AES/GCM/NoPadding"
  private val IvBytes = 12
  private val TagBits = 128
  private val Info = "sbirds-secret-box/v2".getBytes(UTF_8)
  private val b64 = Base64.getEncoder

  /**
   * 鍵の元にしてよい長さか. 短ければ Left（設定の誤りの文言）. 各サービスの設定の読み取りで、APP_SECRET に使う
   * （32 文字に満たなければ起動しない. 短い値を使っていたら、新しい値を入れ、前の値を `<name>_PREVIOUS` に入れる）.
   */
  def checkSecret(secret: String, name: String = "APP_SECRET"): Either[String, String] =
    Either.cond(
      secret.length >= MinSecretLength,
      secret,
      s"$name は ${MinSecretLength} 文字以上の乱数にしてください（openssl rand -base64 48 など. " +
        s"今の値を使い続けるときは、新しい値を $name に、今の値を ${name}_PREVIOUS に入れてください）"
    )

  /** 前の secret の一覧（`APP_SECRET_PREVIOUS` などの、カンマ区切りの値）. 長さは問わない（短い値から入れ替えるため）. */
  def previous(raw: Option[String]): List[String] =
    raw.toList.flatMap(_.split(",").toList).map(_.trim).filter(_.nonEmpty)

  /** 値で引く秘密（公開リンクの値など）を引くためのハッシュ（SHA-256 の 16 進）. 一意の索引の列に入れる. */
  def hash(value: String): String = sha256(value.getBytes(UTF_8)).map(b => f"${b & 0xff}%02x").mkString

  /** 暗号化の文脈（AAD）. 表・列・行の鍵で作る. 暗号化と開くときで同じ値を渡す. */
  def context(table: String, column: String, rowKey: Any): String = s"$table.$column:$rowKey"

  /**
   * URL そのものが鍵の URL（受信 Webhook の URL など）を、一覧・詳細で返すために伏せる（`https://ホスト/…末尾 4 文字`）.
   * 編集の画面から伏せたまま送られてきたら、`unmaskUrl` で今の値に戻す.
   */
  def maskUrl(url: String): String = {
    val host = Try(java.net.URI.create(url)).toOption.flatMap(u =>
      Option(u.getScheme).zip(Option(u.getHost)).map((s, h) => s"$s://$h")
    ).getOrElse("")
    s"$host/…${url.takeRight(4)}"
  }

  /** 送られてきた URL が、今の URL を伏せたもののままなら今の URL（変えない）. そうでなければ送られてきた URL. */
  def unmaskUrl(submitted: String, current: String): String =
    if submitted == maskUrl(current) then current else submitted

  private def sha256(b: Array[Byte]): Array[Byte] = MessageDigest.getInstance("SHA-256").digest(b)

  private def hmac(key: Array[Byte], data: Array[Byte]): Array[Byte] = {
    val m = Mac.getInstance("HmacSHA256")
    m.init(new SecretKeySpec(if key.isEmpty then new Array[Byte](32) else key, "HmacSHA256"))
    m.doFinal(data)
  }

  /** HKDF-SHA256（RFC 5869）で 32 バイトの鍵を作る（1 ブロックで足りる）. */
  private[auth] def hkdf(ikm: Array[Byte], salt: Array[Byte], info: Array[Byte]): Array[Byte] =
    hmac(hmac(salt, ikm), info :+ 1.toByte)

  private def keyId(key: Array[Byte]): String =
    sha256("sbirds-secret-box/kid:".getBytes(UTF_8) ++ key).take(4).map(b => f"${b & 0xff}%02x").mkString
}

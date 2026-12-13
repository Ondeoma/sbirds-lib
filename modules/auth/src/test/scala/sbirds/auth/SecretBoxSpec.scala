package sbirds.auth

import java.nio.charset.StandardCharsets.UTF_8
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.{GCMParameterSpec, SecretKeySpec}

class SecretBoxSpec extends munit.FunSuite {

  private val s = "s" * 40
  private val ctx = SecretBox.context("webhook", "secret_enc", "1")

  /** 前の lib（v1）の暗号化. 鍵は SHA-256(salt + secret)、AAD なし. withPrefix が false なら接頭辞なし、aad で AAD を付ける（skiwi の前の形）. */
  private def legacy(secret: String,
                     salt: String,
                     plain: String,
                     withPrefix: Boolean = true,
                     aad: Option[String] = None) = {
    val key = new SecretKeySpec(
      java.security.MessageDigest.getInstance("SHA-256").digest((salt + secret).getBytes(UTF_8)),
      "AES"
    )
    val iv = new Array[Byte](12)
    new SecureRandom().nextBytes(iv)
    val c = Cipher.getInstance("AES/GCM/NoPadding")
    c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv))
    aad.foreach(a => c.updateAAD(a.getBytes(UTF_8)))
    (if withPrefix then "v1:" else "") + Base64.getEncoder.encodeToString(iv ++ c.doFinal(plain.getBytes(UTF_8)))
  }

  test("v2: 同じ secret・salt・文脈で戻せる. 別の salt・別の文脈（行・列）では戻せない") {
    val enc = new SecretBox(s, "a:").encrypt("token", ctx)
    assert(enc.startsWith("v2:"), enc)
    assertEquals(new SecretBox(s, "a:").decrypt(enc, ctx), Some("token"))
    assertEquals(new SecretBox(s, "b:").decrypt(enc, ctx), None)
    assertEquals(new SecretBox(s, "a:").decrypt(enc, SecretBox.context("webhook", "secret_enc", "2")), None)
    assertEquals(new SecretBox(s, "a:").decrypt(enc, SecretBox.context("webhook", "url_enc", "1")), None)
  }

  test("前の形式を読む: v1・接頭辞なし・接頭辞なしで文脈を AAD にしたもの（skiwi）") {
    val box = new SecretBox(s, "a:")
    assertEquals(box.decrypt(legacy(s, "a:", "old"), ctx), Some("old"))
    assertEquals(box.decrypt(legacy(s, "a:", "old", withPrefix = false), ctx), Some("old"))
    assertEquals(box.decrypt(legacy(s, "a:", "old", withPrefix = false, aad = Some(ctx)), ctx), Some("old"))
    assertEquals(box.decrypt(legacy(s, "a:", "old", withPrefix = false, aad = Some(ctx)), "other"), None)
    assertEquals(box.decrypt(legacy(s, "b:", "old"), ctx), None)
    assertEquals(box.decrypt("v1:壊れた値", ctx), None)
    assertEquals(box.decrypt("v2:00000000:AAAA", ctx), None)
  }

  test("鍵の入れ替え: 前の secret の値（v1・v2）を previous で読み、今の鍵の v2 に書き直す") {
    val old = "o" * 40
    val oldBox = new SecretBox(old, "a:")
    val v2old = oldBox.encrypt("x", ctx)
    val v1old = legacy(old, "a:", "y")
    val box = new SecretBox(s, "a:", SecretBox.previous(Some(s" $old , ")))
    assertEquals(box.decrypt(v2old, ctx), Some("x"))
    assertEquals(box.decrypt(v1old, ctx), Some("y"))
    assert(box.needsRewrite(v2old))
    assert(box.needsRewrite(v1old))
    val re = box.rewrite(v2old, ctx).get
    assert(re.startsWith(box.currentPrefix))
    assert(!box.needsRewrite(re))
    assertEquals(new SecretBox(s, "a:").decrypt(re, ctx), Some("x"))
    // 前の secret を外すと、書き直していない値は読めない
    assertEquals(new SecretBox(s, "a:").decrypt(v2old, ctx), None)
    // 鍵の ID は secret ごとに違い、同じ secret なら同じ
    assertNotEquals(oldBox.currentPrefix, box.currentPrefix)
    assertEquals(new SecretBox(s, "a:").currentPrefix, box.currentPrefix)
  }

  test("HKDF-SHA256: RFC 5869 の試験の値（Test Case 1 の先頭 32 バイト）") {
    def hex(h: String) = h.grouped(2).map(Integer.parseInt(_, 16).toByte).toArray
    val okm =
      SecretBox.hkdf(Array.fill(22)(0x0b.toByte), hex("000102030405060708090a0b0c"), hex("f0f1f2f3f4f5f6f7f8f9"))
    assertEquals(
      okm.map(b => f"${b & 0xff}%02x").mkString,
      "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf"
    )
  }

  test("checkSecret: 32 文字に満たない秘密を断る. previous: カンマ区切りを読み、空を除く") {
    assert(SecretBox.checkSecret("short").isLeft)
    assertEquals(SecretBox.checkSecret("x" * 32), Right("x" * 32))
    assertEquals(SecretBox.previous(Some("a, b,,")), List("a", "b"))
    assertEquals(SecretBox.previous(None), Nil)
  }

  test("maskUrl: ホストと末尾 4 文字だけを残す. unmaskUrl: 伏せたままなら今の値に戻す") {
    val u = "https://chat.example.com/api/hooks/in/abcdefgh1234"
    assertEquals(SecretBox.maskUrl(u), "https://chat.example.com/…1234")
    assertEquals(SecretBox.unmaskUrl(SecretBox.maskUrl(u), u), u)
    assertEquals(SecretBox.unmaskUrl("https://other.example.com/x", u), "https://other.example.com/x")
    assertEquals(SecretBox.maskUrl("壊れた URL abcd"), "/…abcd")
  }
}

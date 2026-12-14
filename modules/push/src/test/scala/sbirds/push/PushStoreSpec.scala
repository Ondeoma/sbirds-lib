package sbirds.push

import sbirds.auth.SecretBox

class PushStoreSpec extends munit.FunSuite {
  private val secret = "push-store-spec-secret-0123456789abcdef"
  private val box = new SecretBox(secret, "push-spec:")

  test("VAPID の秘密鍵: 暗号文は開き、前の版の平文はそのまま読む（書き直しの対象）") {
    val priv = WebPush.generateKeys().privateKey
    val enc = box.encrypt(priv, PushStore.PrivateContext)
    assertEquals(PushStore.open(Some(box), enc), Some(priv))
    assert(!box.needsRewrite(enc))
    assertEquals(PushStore.open(Some(box), priv), Some(priv))
    assert(box.needsRewrite(priv))
  }

  test("VAPID の秘密鍵: 鍵・文脈が違う暗号文、形の違う値は開かない") {
    val priv = WebPush.generateKeys().privateKey
    val other = new SecretBox("another-secret-0123456789abcdefghij", "push-spec:")
    assertEquals(PushStore.open(Some(other), box.encrypt(priv, PushStore.PrivateContext)), None)
    assertEquals(PushStore.open(Some(box), box.encrypt(priv, "push_config.vapid_private:2")), None)
    assertEquals(PushStore.open(Some(box), "not-a-key"), None)
    // 前の鍵（APP_SECRET_PREVIOUS）の値は開け、書き直しの対象になる
    val rotated = new SecretBox("rotated-secret-0123456789abcdefghijk", "push-spec:", List(secret))
    val old = box.encrypt(priv, PushStore.PrivateContext)
    assertEquals(PushStore.open(Some(rotated), old), Some(priv))
    assert(rotated.needsRewrite(old))
    // box が無い（APP_SECRET が決まっていない）なら平文だけ読め、暗号文は開かない
    assertEquals(PushStore.open(None, priv), Some(priv))
    assertEquals(PushStore.open(None, old), None)
  }
}

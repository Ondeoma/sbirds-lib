package sbirds.auth

class SecretBoxSpec extends munit.FunSuite {

  test("暗号化した値を同じ secret・salt で戻せる. 別の salt では戻せない") {
    val s = "s" * 40
    val enc = new SecretBox(s, "a:").encrypt("token")
    assertEquals(new SecretBox(s, "a:").decrypt(enc), Some("token"))
    assertEquals(new SecretBox(s, "b:").decrypt(enc), None)
  }

  test("checkSecret: 32 文字に満たない秘密を断る") {
    assert(SecretBox.checkSecret("short").isLeft)
    assertEquals(SecretBox.checkSecret("x" * 32), Right("x" * 32))
  }
}

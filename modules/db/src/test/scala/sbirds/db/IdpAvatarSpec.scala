package sbirds.db

import java.time.Instant

class IdpAvatarSpec extends munit.FunSuite {

  test("bust: 版（v=）を付け直し、ほかのクエリは残す") {
    val at = Instant.ofEpochSecond(1700000000L)
    assertEquals(IdpAvatar.bust("https://auth.example/avatars/1", at), "https://auth.example/avatars/1?v=1700000000")
    assertEquals(
      IdpAvatar.bust("https://auth.example/avatars/1?v=5", at),
      "https://auth.example/avatars/1?v=1700000000"
    )
    assertEquals(IdpAvatar.bust("https://x.example/a?s=64&v=5", at), "https://x.example/a?s=64&v=1700000000")
  }

  test("useLocal: 連携していなければ true、連携していれば false") {
    try {
      IdpAvatar.set(false)
      assertEquals(IdpAvatar.useLocal.update.sql.trim, "true")
      IdpAvatar.set(true)
      assertEquals(IdpAvatar.useLocal.update.sql.trim, "false")
    } finally IdpAvatar.set(false)
  }
}

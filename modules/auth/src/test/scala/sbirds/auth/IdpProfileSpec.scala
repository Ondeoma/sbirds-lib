package sbirds.auth

import io.circe.Json
import io.circe.syntax.*

import java.time.Instant

class IdpProfileSpec extends munit.FunSuite {

  test("名前は name・preferred_username・email の順. 無い値・空の値は None") {
    def name(kv: (String, String)*) = IdpProfile.of(Json.fromFields(kv.map((k, v) => k -> v.asJson))).name
    assertEquals(name("name" -> "山田", "preferred_username" -> "yamada", "email" -> "y@example.com"), Some("山田"))
    assertEquals(name("name" -> "", "preferred_username" -> "yamada", "email" -> "y@example.com"), Some("yamada"))
    assertEquals(name("email" -> "y@example.com"), Some("y@example.com"))
    assertEquals(IdpProfile.of(Json.obj()), IdpProfile(None, None, None, None, None))
  }

  test("email_verified は文字列でも読む. updated_at は秒") {
    val p = IdpProfile.of(Json.obj("email_verified" -> "true".asJson, "updated_at" -> 1700000000L.asJson))
    assertEquals(p.emailVerified, Some(true))
    assertEquals(p.updatedAt, Some(Instant.ofEpochSecond(1700000000L)))
  }
}

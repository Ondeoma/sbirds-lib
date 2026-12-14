package sbirds.auth

import io.circe.Json
import io.circe.syntax.*

class AppNamesSpec extends munit.FunSuite {

  test("ID トークンのクレームから表示名とロゴを読む") {
    val claims = Json.obj(
      "sbirds_apps" -> Map("skea" -> "開発の課題", "stui" -> "チャット").asJson,
      "sbirds_app" -> "開発の課題".asJson,
      "sbirds_logos" -> Map("stui" -> "https://idp/app-icons/1").asJson,
      "sbirds_app_logo" -> "https://idp/brand-logos/2".asJson
    )
    assertEquals(
      AppNames.fromClaims(claims),
      Map(
        "skea" -> "開発の課題",
        "stui" -> "チャット",
        "_self" -> "開発の課題",
        "_logo:stui" -> "https://idp/app-icons/1",
        "_logo:_self" -> "https://idp/brand-logos/2"
      )
    )
  }

  test("iss・aud・sub がそろっていれば、アカウントの確認に使うキーも入れる（aud は配列でもよい）") {
    val one = Json.obj("iss" -> "https://idp".asJson, "aud" -> "skea".asJson, "sub" -> "u1".asJson)
    assertEquals(
      AppNames.fromClaims(one),
      Map("_sso:iss" -> "https://idp", "_sso:aud" -> "skea", "_sso:sub" -> "u1")
    )
    assertEquals(
      AppNames.fromClaims(one.deepMerge(Json.obj("aud" -> List("stui", "x").asJson))).get("_sso:aud"),
      Some("stui")
    )
    // どれかが無ければ入れない
    assertEquals(AppNames.fromClaims(Json.obj("iss" -> "https://idp".asJson, "sub" -> "u1".asJson)), Map.empty)
  }

  test("クレームがなければ空") {
    assertEquals(AppNames.fromClaims(Json.obj("sub" -> "x".asJson)), Map.empty[String, String])
    assertEquals(AppNames.fromIdToken("壊れた値"), Map.empty[String, String])
  }

  test("セッションに持つのは要る項目だけで、前の版が持った ID トークンも読める") {
    val enc = java.util.Base64.getUrlEncoder.withoutPadding()
    def b64(j: Json) = enc.encodeToString(j.noSpaces.getBytes("UTF-8"))
    val claims = Json.obj(
      "iss" -> "https://idp".asJson,
      "aud" -> "skea".asJson,
      "sub" -> "u1".asJson,
      "email" -> "y@example.com".asJson,
      "nonce" -> "n1".asJson,
      "sbirds_apps" -> Map("stui" -> "チャット").asJson
    )
    val jwt = b64(Json.obj("alg" -> "ML-DSA-65".asJson)) + "." + b64(claims) + ".sig"
    val stored = AppNames.claimsOf(jwt)
    val kept = io.circe.parser.parse(stored).toOption.flatMap(_.asObject).map(_.keys.toSet)
    assertEquals(kept, Some(Set("iss", "aud", "sub", "sbirds_apps")))
    assert(!stored.contains("sig") && !stored.contains("y@example.com"))
    assertEquals(AppNames.fromStored(stored), AppNames.fromIdToken(jwt))
    assertEquals(AppNames.fromStored(stored).get("stui"), Some("チャット"))
    assertEquals(AppNames.claimsOf("壊れた値"), "{}")
    assertEquals(AppNames.fromStored("{}"), Map.empty[String, String])
  }
}

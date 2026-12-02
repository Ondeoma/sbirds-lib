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
}

package sbirds.observe

class TelemetrySpec extends munit.FunSuite {

  test("環境は DEPLOY_ENV、なければ DEV_LOGIN=true のとき development、どちらもなければ送らない") {
    assertEquals(Telemetry.environment(Map("DEPLOY_ENV" -> " production ")), Some("production"))
    assertEquals(Telemetry.environment(Map("DEPLOY_ENV" -> "staging", "DEV_LOGIN" -> "true")), Some("staging"))
    assertEquals(Telemetry.environment(Map("DEPLOY_ENV" -> " ", "DEV_LOGIN" -> "TRUE")), Some("development"))
    assertEquals(Telemetry.environment(Map("DEV_LOGIN" -> "false")), None)
    assertEquals(Telemetry.environment(Map.empty), None)
  }

  test("リソースの属性") {
    assertEquals(
      Telemetry.resourceAttributes("0.1.0-1a2b3c4d5e6f", Map("DEPLOY_ENV" -> "production")),
      Map(
        "service.version" -> "0.1.0-1a2b3c4d5e6f",
        "service.namespace" -> "sbirds",
        "deployment.environment.name" -> "production"
      )
    )
    assertEquals(
      Telemetry.resourceAttributes(" ", Map.empty),
      Map("service.version" -> "dev", "service.namespace" -> "sbirds")
    )
  }
}

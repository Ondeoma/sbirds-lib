package sbirds.http

import java.time.Instant

/** AgentAdminRoutes の期限の決め方. */
class AgentAdminRoutesSpec extends munit.FunSuite {

  private val now = Instant.parse("2026-01-01T00:00:00Z")
  private def days(n: Int) = Some(now.plusSeconds(n.toLong * 86400))

  test("期限: 指定が無ければ上限（上限も無ければ期限なし）、上限を超えれば上限") {
    assertEquals(AgentAdminRoutes.expiry(None, None, now), None)
    assertEquals(AgentAdminRoutes.expiry(Some(0), None, now), None)
    assertEquals(AgentAdminRoutes.expiry(Some(30), None, now), days(30))
    assertEquals(AgentAdminRoutes.expiry(None, Some(365), now), days(365))
    assertEquals(AgentAdminRoutes.expiry(Some(90), Some(365), now), days(90))
    assertEquals(AgentAdminRoutes.expiry(Some(9999), Some(365), now), days(365))
  }
}

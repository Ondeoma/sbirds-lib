package sbirds.db

class DatabaseSpec extends munit.FunSuite {

  test("redact: ログの文から JDBC の URL と DB のユーザー名を伏せる") {
    val m =
      "Unable to obtain connection from database (jdbc:postgresql://db.internal:5432/app?ssl=true) for user 'app_owner': refused"
    val r = Database.redact(m)
    assert(!r.contains("db.internal") && !r.contains("app_owner"), r)
    assert(r.contains("jdbc:***") && r.contains("refused"), r)
    assertEquals(Database.redact(null), "null")
  }
}

package sbirds.testkit

/** テスト用の DB の見分け（migrateRecreating が作り直すのは _test で終わる DB だけ）. */
class DbSuiteSpec extends munit.FunSuite {

  test("isTestDb: DB の名前が _test で終わるものだけ") {
    assert(DbSuite.isTestDb("jdbc:postgresql://localhost:54455/spiwakawaka_test"))
    assert(DbSuite.isTestDb("jdbc:postgresql://localhost:54455/spiwakawaka_test?sslmode=disable"))
    assert(!DbSuite.isTestDb("jdbc:postgresql://localhost:54455/spiwakawaka"))
    assert(!DbSuite.isTestDb("jdbc:postgresql://localhost:54455/spiwakawaka_test_old"))
    assert(!DbSuite.isTestDb("jdbc:postgresql://db_test:5432/prod"))
  }
}

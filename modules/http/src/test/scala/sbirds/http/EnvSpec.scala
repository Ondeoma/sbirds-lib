package sbirds.http

class EnvSpec extends munit.FunSuite {

  private def env(kv: (String, String)*) = new Env(Map(kv*).get)

  test("localUrl: 手元のホストだけ") {
    List(
      "http://localhost:8090",
      "http://127.0.0.1:8090/",
      "http://[::1]:8090",
      "https://app.localhost",
      "http://LOCALHOST"
    )
      .foreach(u => assert(Env.localUrl(u), u))
    List(
      "https://skea.example.com",
      "http://localhost.example.com",
      "http://127.0.0.1.example.com",
      "http://10.0.0.5:8090",
      "http://example.com/?u=http://localhost",
      "http://localhost@example.com",
      "localhost",
      ""
    ).foreach(u => assert(!Env.localUrl(u), u))
  }

  test("devLogin: 公開 URL が手元か、プレビューのときだけ有効. どちらでもなければ起動させない") {
    assertEquals(env().devLogin("https://skea.example.com"), Right(false))
    assertEquals(env("DEV_LOGIN" -> "false").devLogin("http://localhost:8090"), Right(false))
    assertEquals(env("DEV_LOGIN" -> "true").devLogin("http://localhost:8090"), Right(true))
    assert(env("DEV_LOGIN" -> "true").devLogin("https://skea.example.com").isLeft)
    assertEquals(
      env("DEV_LOGIN" -> "true", "DEPLOY_ENV" -> "preview").devLogin("https://a--skea.pv.example.com"),
      Right(true)
    )
    assert(env("DEV_LOGIN" -> "true", "DEPLOY_ENV" -> "production").devLogin("https://skea.example.com").isLeft)
    assert(env("DEV_LOGIN" -> "TRUE").devLogin("http://192.168.1.10:8090").isLeft)
  }

  test("bindHost: BIND_HOST → 古い名前の順に読み、無ければ開発用のログインかで決める") {
    assertEquals(env().bindHost(devLogin = false).map(_.toString), Right("0.0.0.0"))
    assertEquals(env().bindHost(devLogin = true).map(_.toString), Right("127.0.0.1"))
    assertEquals(env("BIND_HOST" -> "10.0.0.5").bindHost(devLogin = true).map(_.toString), Right("10.0.0.5"))
    assertEquals(env("HTTP_BIND" -> "::1").bindHost(false, "HTTP_BIND").map(_.toString), Right("::1"))
    assertEquals(
      env("BIND_HOST" -> "127.0.0.1", "HTTP_BIND" -> "0.0.0.0").bindHost(false, "HTTP_BIND").map(_.toString),
      Right("127.0.0.1")
    )
    assertEquals(env("HTTP_BIND" -> "a b").bindHost(false, "HTTP_BIND"), Left("HTTP_BIND は IP アドレスかホスト名で書いてください"))
    assert(env("HTTP_BIND" -> "10.0.0.5").bindHost(false).map(_.toString) == Right("0.0.0.0"))
  }

  test("nodeId: NODE_ID があればその値（100 文字まで）. 無ければホスト名と乱数（呼ぶたびに違う）") {
    assertEquals(env("NODE_ID" -> " app1 ").nodeId, "app1")
    assertEquals(env("NODE_ID" -> "x" * 150).nodeId.length, 100)
    val a = env().nodeId
    assert(a.startsWith(Env.hostName + "-"), a)
    assertNotEquals(a, env().nodeId)
  }
}

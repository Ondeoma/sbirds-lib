package sbirds.db

/** 複数台の構成の設定（環境変数）. */
class ClusterConfigSpec extends munit.FunSuite {

  private def env(m: (String, String)*): String => Option[String] = m.toMap.get

  test("NODE_URL がなければ 1 台") {
    assertEquals(ClusterConfig.fromEnv(env()), Right(None))
  }

  test("NODE_URL と CLUSTER_SECRET を読む") {
    val c = ClusterConfig.fromEnv(env(
      "NODE_URL" -> "http://10.0.0.2:8080/",
      "NODE_ID" -> "n2",
      "CLUSTER_SECRET" -> "0123456789abcdef"
    ))
    assertEquals(c.map(_.map(x => (x.nodeId, x.internalUrl))), Right(Some(("n2", "http://10.0.0.2:8080"))))
    assert(c.toOption.flatten.exists(_.authorized("0123456789abcdef")))
    assert(!c.toOption.flatten.exists(_.authorized("0123456789abcdeX")))
  }

  test("秘密値が短い・雛形のまま・URL が正しくなければ断る") {
    assert(ClusterConfig.fromEnv(env("NODE_URL" -> "http://a:1", "CLUSTER_SECRET" -> "short")).isLeft)
    assert(ClusterConfig.fromEnv(env("NODE_URL" -> "http://a:1", "CLUSTER_SECRET" -> "change-me-0123456789")).isLeft)
    assert(ClusterConfig.fromEnv(env("NODE_URL" -> "http://a:1")).isLeft)
    assert(ClusterConfig.fromEnv(env("NODE_URL" -> "a:1", "CLUSTER_SECRET" -> "0123456789abcdef")).isLeft)
  }
}

package sbirds.auth

/**
 * APIキー: サービスごとの接頭辞（例: skea_）で始まるランダム値。DB にはハッシュだけを保存し、画面には先頭の prefix だけ出す。
 * 各サービスでは `object ApiKeys extends sbirds.auth.ApiKeys("skea_")` のように使う。
 */
class ApiKeys(val Prefix: String) {
  def generate(): (String, String) = {
    val key = Prefix + Crypto.randomToken(30)
    (key, key.take(Prefix.length + 6))
  }

  def looksLike(s: String): Boolean = s.startsWith(Prefix)
}

package sbirds.http

import cats.effect.*
import cats.effect.unsafe.implicits.global
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*
import sbirds.auth.SecretBox
import sbirds.db.JobLock

/** SecretRewrap: 保存した秘密の値を今の鍵の v2 に書き直す. DB を使うので SBIRDS_TEST_DB_URL があるときだけ流す. */
class SecretRewrapSpec extends munit.FunSuite {

  private val dbUrl = sys.env.get("SBIRDS_TEST_DB_URL").filter(_.nonEmpty)

  private def withXa(body: Transactor[IO] => Unit): Unit = {
    assume(dbUrl.isDefined, "SBIRDS_TEST_DB_URL がないので DB を使う確かめは飛ばします")
    val schema = s"sbl_rewrap_${java.util.UUID.randomUUID().toString.replace("-", "").take(12)}"
    val user = sys.env.getOrElse("SBIRDS_TEST_DB_USER", "")
    val password = sys.env.getOrElse("SBIRDS_TEST_DB_PASSWORD", "")
    val base = Transactor.fromDriverManager[IO]("org.postgresql.Driver", dbUrl.get, user, password, None)
    sql"create schema if not exists ${Fragment.const(schema)}".update.run.transact(base).unsafeRunSync()
    val sep = if dbUrl.get.contains("?") then "&" else "?"
    val xa =
      Transactor.fromDriverManager[IO](
        "org.postgresql.Driver",
        s"${dbUrl.get}${sep}currentSchema=$schema",
        user,
        password,
        None
      )
    try {
      List(
        sql"create table job_lock (name text primary key, holder text not null, expires_at timestamptz not null)",
        sql"create table hook (id int primary key, secret_enc text)",
        sql"create table integration_token (user_id uuid, provider text, token_enc text not null, primary key (user_id, provider))",
        sql"create table share (id int primary key, kind text, token text, token_hash text unique, token_enc text)",
        sql"create table link (user_id int primary key, token_enc bytea not null)"
      ).foreach(_.update.run.transact(xa).unsafeRunSync())
      body(xa)
    } finally sql"drop schema if exists ${Fragment.const(schema)} cascade".update.run.transact(base).unsafeRunSync()
  }

  test("前の鍵・前の形式の値を今の鍵の v2 に書き直す. 開けない値は残す. 2 回目は何もしない") {
    withXa { xa =>
      val old = new SecretBox("o" * 40, "t:")
      val box = new SecretBox("n" * 40, "t:", List("o" * 40))
      val col = SecretRewrap.Column("hook", "secret_enc")
      def ctx(id: Int) = SecretBox.context("hook", "secret_enc", id)
      val uid = java.util.UUID.randomUUID()
      val tokCtx = SecretBox.context("integration_token", "token_enc", s"$uid:stui")
      val rows = List(
        1 -> Some(old.encrypt("a", ctx(1))),
        2 -> Some(box.encrypt("b", ctx(2))),
        3 -> Some(new SecretBox("x" * 40, "t:").encrypt("c", ctx(3))),
        4 -> None,
        // 空の文字列は秘密の無い行（数えない）
        6 -> Some(""),
        // 別の行の暗号文を写したもの（文脈が合わないので開けない）
        5 -> Some(old.encrypt("e", ctx(1)))
      )
      rows.foreach((id, v) => sql"insert into hook values ($id, $v)".update.run.transact(xa).unsafeRunSync())
      sql"insert into integration_token values ($uid, 'stui', ${old.encrypt("tok", tokCtx)})".update.run.transact(xa)
        .unsafeRunSync()

      val r = SecretRewrap.column(xa, box, col).unsafeRunSync()
      assertEquals(r, SecretRewrap.Result(1, 2))
      val after = sql"select id, secret_enc from hook order by id".query[(Int, Option[String])].to[List].transact(xa)
        .unsafeRunSync().toMap
      assert(after(1).get.startsWith(box.currentPrefix))
      assertEquals(box.decrypt(after(1).get, ctx(1)), Some("a"))
      assertEquals(after(2), rows(1)._2)
      assertEquals(after(3), rows(2)._2)
      assertEquals(after(4), None)

      // 2 回目: 書き直すものは無い（開けない 2 件は、また数える）
      assertEquals(SecretRewrap.column(xa, box, col).unsafeRunSync(), SecretRewrap.Result(0, 2))

      // 複数の列の行の鍵（integration_token）. run は JobLock を取って全部の列を流す
      SecretRewrap.run(xa, new JobLock(xa, "node-a"), box)(List(SecretRewrap.IntegrationToken)).unsafeRunSync()
      val tok = sql"select token_enc from integration_token".query[String].unique.transact(xa).unsafeRunSync()
      assert(tok.startsWith(box.currentPrefix))
      assertEquals(box.decrypt(tok, tokCtx), Some("tok"))
    }
  }

  test("表・列の名前の形でなければ作れない") {
    intercept[IllegalArgumentException](SecretRewrap.Column("hook; drop", "secret_enc"))
    intercept[IllegalArgumentException](SecretRewrap.Column("hook", "secret_enc", Nil))
  }

  test("平文の列を暗号文とハッシュの列に移し、平文を null にする（条件に合う行だけ）. 2 回目は何もしない") {
    withXa { xa =>
      val box = new SecretBox("n" * 40, "t:")
      List((1, "link", "abc"), (2, "link", "def"), (3, "other", "ghi"))
        .foreach((id, k, t) =>
          sql"insert into share (id, kind, token) values ($id, $k, $t)".update.run.transact(xa).unsafeRunSync()
        )
      val p =
        SecretRewrap.Plain("share", "token", "token_enc", hash = Some("token_hash"), where = Some("kind = 'link'"))
      assertEquals(SecretRewrap.plain(xa, box, p).unsafeRunSync(), SecretRewrap.Result(2, 0))
      val rows = sql"select id, token, token_hash, token_enc from share order by id"
        .query[(Int, Option[String], Option[String], Option[String])].to[List].transact(xa).unsafeRunSync()
      assertEquals(rows.map(_._2), List(None, None, Some("ghi")))
      assertEquals(rows.head._3, Some(SecretBox.hash("abc")))
      assertEquals(box.decrypt(rows.head._4.get, SecretBox.context("share", "token_enc", 1)), Some("abc"))
      assertEquals(box.reveal(rows(2)._4, rows(2)._2, SecretBox.context("share", "token_enc", 3)), Some("ghi"))
      assertEquals(SecretRewrap.plain(xa, box, p).unsafeRunSync(), SecretRewrap.Result(0, 0))
    }
  }

  test("bytea の列: 前の形（iv + 暗号文の生のバイト列）を v2 の文字列に書き直す") {
    withXa { xa =>
      val old = new SecretBox("o" * 40, "")
      val box = new SecretBox("n" * 40, "", List("o" * 40))
      val ctx = SecretBox.context("link", "token_enc", 7)
      // 前の lib の v1 から "v1:" と base64 を外した生のバイト列（skaka の前の持ち方）
      val legacy = java.util.Base64.getDecoder.decode(legacyV1("o" * 40, "", "tok").stripPrefix("v1:"))
      sql"insert into link values (7, $legacy)".update.run.transact(xa).unsafeRunSync()
      sql"insert into link values (8, ${box.encrypt("now", SecretBox.context("link", "token_enc", 8)).getBytes("UTF-8")})"
        .update.run.transact(xa).unsafeRunSync()
      val col = SecretRewrap.Column("link", "token_enc", List("user_id"), bytes = true)
      assertEquals(SecretRewrap.column(xa, box, col).unsafeRunSync(), SecretRewrap.Result(1, 0))
      val v = sql"select token_enc from link where user_id = 7".query[Array[Byte]].unique.transact(xa).unsafeRunSync()
      assertEquals(box.decrypt(new String(v, "UTF-8"), ctx), Some("tok"))
      assertEquals(SecretRewrap.column(xa, box, col).unsafeRunSync(), SecretRewrap.Result(0, 0))
      assert(old.currentPrefix != box.currentPrefix)
    }
  }

  /** 前の lib の v1 の暗号化（鍵は SHA-256(salt + secret)、AAD なし）. */
  private def legacyV1(secret: String, salt: String, plain: String): String = {
    import javax.crypto.Cipher
    import javax.crypto.spec.{GCMParameterSpec, SecretKeySpec}
    val key = new SecretKeySpec(
      java.security.MessageDigest.getInstance("SHA-256").digest((salt + secret).getBytes("UTF-8")),
      "AES"
    )
    val iv = Array.fill[Byte](12)(1)
    val c = Cipher.getInstance("AES/GCM/NoPadding")
    c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv))
    "v1:" + java.util.Base64.getEncoder.encodeToString(iv ++ c.doFinal(plain.getBytes("UTF-8")))
  }
}

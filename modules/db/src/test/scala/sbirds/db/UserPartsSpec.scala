package sbirds.db

import cats.effect.*
import cats.effect.unsafe.implicits.global
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*

import java.time.Instant
import java.util.UUID

/** 各サービスの UserStore に混ぜる部品（UserAdmin・UserGroups・ApiKeys・ApiTokenRows・SavedAvatar・KeyedAvatar）. DB を使う. */
class UserPartsSpec extends munit.FunSuite {

  private val dbUrl = sys.env.get("SBIRDS_TEST_DB_URL").filter(_.nonEmpty)

  private class Users(xa: Transactor[IO])
    extends TxStore(xa)
    with UserAdmin
    with UserGroups
    with ApiKeys
    with ApiTokenRows
    with SavedAvatar
    with KeyedAvatar {
    // エージェントは対象にしない. OAuth で発行したトークンは一覧に出さない. 無効にしたら印を残す
    override protected def updatable: Fragment = fr"and sub not like 'agent:%'"
    override protected def oauthClient: Fragment = fr0"oauth_client"
    override protected def ownTokens: Fragment = fr"and oauth_client is null"
    override protected def onDisabled(id: UUID): ConnectionIO[Unit] =
      sql"update app_user set name = 'closed' where id = $id".update.run.map(_ => ())
    def touch(id: UUID, at: Instant): IO[Int] = tx(touchKey(id, at))
    def one[A: Read](q: Fragment): IO[A] = tx(q.query[A].unique)
    def run(q: Fragment): IO[Int] = tx(q.update.run)
  }

  private def withUsers(body: Users => IO[Unit]): Unit = {
    assume(dbUrl.isDefined, "SBIRDS_TEST_DB_URL がないので DB を使う確かめは飛ばします")
    val schema = s"sbl_usr_${UUID.randomUUID().toString.replace("-", "").take(12)}"
    val user = sys.env.getOrElse("SBIRDS_TEST_DB_USER", "")
    val password = sys.env.getOrElse("SBIRDS_TEST_DB_PASSWORD", "")
    def xa(url: String) = Transactor.fromDriverManager[IO]("org.postgresql.Driver", url, user, password, None)
    val base = xa(dbUrl.get)
    sql"create schema ${Fragment.const(schema)}".update.run.transact(base).unsafeRunSync()
    val us = new Users(xa(s"${dbUrl.get}${if dbUrl.get.contains("?") then "&" else "?"}currentSchema=$schema"))
    val tables = List(
      sql"""create table app_user (id uuid primary key, sub text not null unique, name text not null, email text,
            timezone text, is_admin boolean not null default false, disabled boolean not null default false,
            idp_revoked_at timestamptz, avatar_url text, idp_avatar_url text, avatar_key text, avatar_version int)""",
      sql"create table session (user_id uuid not null)",
      sql"create table user_group (id uuid primary key, name text not null unique)",
      sql"create table group_member (group_id uuid not null, user_id uuid not null, primary key (group_id, user_id))",
      sql"create table api_key (id uuid primary key, user_id uuid not null, last_used_at timestamptz, revoked_at timestamptz)",
      sql"""create table api_token (id uuid primary key, user_id uuid not null, name text not null, prefix text not null,
            token_hash bytea not null, scope text not null, created_at timestamptz not null default now(),
            expires_at timestamptz, last_used_at timestamptz, revoked_at timestamptz, oauth_client text)""",
      sql"""create table user_avatar (user_id uuid primary key, content_type text not null, data bytea not null,
            updated_at timestamptz not null default now())"""
    )
    try {
      tables.foreach(t => us.run(t).unsafeRunSync())
      body(us).unsafeRunSync()
    } finally sql"drop schema ${Fragment.const(schema)} cascade".update.run.transact(base).unsafeRunSync()
  }

  private def id(us: Users, sub: String): IO[UUID] = us.one[UUID](fr"select id from app_user where sub = $sub")

  test("登録は 1 回だけ. 名前・管理者の変更と、無効にしたときのセッションの削除") {
    withUsers { us =>
      for {
        _ <- us.preRegister("u1", "一郎", None)
        _ <- us.preRegister("u1", "別の名前", None)
        _ <- us.preRegister("agent:x", "エージェント", None)
        a <- id(us, "u1")
        g <- id(us, "agent:x")
        _ <- us.updateMe(a, Some("  "), Some("Asia/Tokyo"))
        r1 <- us.one[(String, Option[String])](fr"select name, timezone from app_user where id = $a")
        _ = assertEquals(r1, ("一郎", Some("Asia/Tokyo")))
        _ <- us.run(sql"insert into session values ($a)")
        ok <- us.update(a, Some(true), None)
        n1 <- us.one[Int](fr"select count(*)::int from session")
        _ = assertEquals((ok, n1), (true, 1))
        off <- us.update(a, None, Some(true))
        r2 <- us.one[(Boolean, Boolean, String, Int)](
          fr"select is_admin, disabled, name, (select count(*)::int from session) from app_user where id = $a"
        )
        _ = assertEquals((off, r2), (true, (true, true, "closed", 0)))
        // 対象にしない人・いない人は変えず false. 変えるものがなければ、いるかどうか
        ag <- us.update(g, Some(true), None)
        none <- us.update(UUID.randomUUID(), Some(true), None)
        same <- us.update(g, None, None)
        _ = assertEquals((ag, none, same), (false, false, true))
        usable <- us.one[Int](fr"select count(*)::int from app_user u where" ++ UserAdmin.usable("u"))
      } yield assertEquals(usable, 1)
    }
  }

  test("グループは渡した名前に合わせる（空・重なりは除く）") {
    withUsers { us =>
      def names(u: UUID) = us.one[Option[String]](
        fr"select string_agg(g.name, ',' order by g.name) from group_member m join user_group g on g.id = m.group_id where m.user_id = $u"
      )
      for {
        _ <- us.preRegister("u1", "一郎", None)
        a <- id(us, "u1")
        _ <- us.syncGroups(a, List("dev", " ops ", "dev", ""))
        n1 <- names(a)
        _ <- us.syncGroups(a, List("ops"))
        n2 <- names(a)
      } yield assertEquals((n1, n2), (Some("dev,ops"), Some("ops")))
    }
  }

  test("API キー・トークンは本人だけが失効できる. 最後に使った時刻は 1 分に 1 回だけ書く") {
    withUsers { us =>
      val (me, other, k) = (UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
      val now = Instant.parse("2026-01-01T00:00:00Z")
      for {
        _ <- us.run(sql"insert into api_key (id, user_id) values ($k, $me)")
        t <- List(now, now.plusSeconds(30), now.plusSeconds(90)).foldLeft(IO.pure(List.empty[Int]))((acc, at) =>
          acc.flatMap(l => us.touch(k, at).map(l :+ _))
        )
        _ = assertEquals(t, List(1, 0, 1))
        x1 <- us.revokeKey(other, k)
        x2 <- us.revokeKey(me, k)
        x3 <- us.revokeKey(me, k)
        _ = assertEquals((x1, x2, x3), (false, true, false))
        t1 <- us.createToken(me, "名前", "sk_ab", Array[Byte](1), "read", None)
        t2 <- us.createToken(me, "連携", "sk_cd", Array[Byte](2), "read", None)
        _ <- us.run(sql"update api_token set oauth_client = 'skea' where id = ${t2.id}")
        l <- us.tokens(me)
        _ = assertEquals(l.map(x => (x.id, x.name, x.oauthClient)), List((t1.id, "名前", None)))
        y1 <- us.revokeToken(other, t1.id)
        y2 <- us.revokeToken(me, t2.id)
        y3 <- us.revokeToken(me, t1.id)
        l2 <- us.tokens(me)
      } yield assertEquals((y1, y2, y3, l2), (false, false, true, Nil))
    }
  }

  test("アイコン: DB に保存するもの（版が進む）と、キーで持つもの（前のキーを返す）") {
    withUsers { us =>
      def url(u: UUID) = us.one[(Option[String], Boolean)](
        fr"select" ++ SavedAvatar.url("u") ++ fr"," ++ SavedAvatar.uploaded("u") ++ fr"from app_user u where id = $u"
      )
      for {
        _ <- us.preRegister("u1", "一郎", None)
        a <- id(us, "u1")
        _ <- us.run(sql"update app_user set avatar_url = 'https://idp/a', idp_avatar_url = 'https://idp/a'")
        _ <- us.saveAvatar(a, "image/png", Array[Byte](1))
        _ <- us.saveAvatar(a, "image/webp", Array[Byte](2))
        u1 <- url(a)
        im <- us.avatar(a)
        _ = assertEquals((u1, im.map(_._1)), ((Some(s"/api/users/$a/avatar?v=2"), true), Some("image/webp")))
        _ <- us.deleteAvatar(a)
        u2 <- url(a)
        gone <- us.avatar(a)
        _ = assertEquals((u2, gone.isEmpty), ((Some("https://idp/a"), false), true))
        o1 <- us.setAvatar(a, Some("k1"), Some("/x?v=1"))
        o2 <- us.setAvatar(a, None, None)
        k <- us.avatarKey(a)
        back <- us.one[Option[String]](fr"select avatar_url from app_user where id = $a")
      } yield assertEquals((o1, o2, k, back), (None, Some("k1"), None, Some("https://idp/a")))
    }
  }
}

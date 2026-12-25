package sbirds.testkit

import cats.effect.IO
import doobie.*
import doobie.implicits.*
import io.circe.Json
import io.circe.syntax.*
import munit.Assertions.assertEquals
import sbirds.auth.{UserEvent, UserEventHandler}

import java.util.UUID

/**
 * サービスの `UserEventHandler` が、変更の知らせ（user-updated）で app_user の名前・メールアドレス・画像を合わせるかの確かめ.
 * 無い値は今のまま・知らない人は作らない・エージェント専用アカウントは変えないことも見る.
 */
object IdpUpdatedCheck {

  /** sub はすでにいる利用者. subColumn は sub の列の名前（コードに書いた定数だけを渡す）. */
  def apply(xa: Transactor[IO], handler: UserEventHandler, sub: String, subColumn: String = "sub"): IO[Unit] = {
    val col = Fragment.const(subColumn)
    val tag = UUID.randomUUID().toString.take(8)
    val email = s"$tag@example.com"
    val pic = s"https://idp.example.com/avatars/$tag"
    def send(sub: String, claims: Json): IO[Unit] = UserEventHandler.dispatch(handler, UserEvent.Updated(sub, claims))
    val now = (fr"select name, email, avatar_url from app_user where" ++ col ++ fr"= $sub")
      .query[(String, Option[String], Option[String])].unique.transact(xa)
    val renamed = Json.obj(
      "name" -> s"改名-$tag".asJson,
      "email" -> email.asJson,
      "email_verified" -> true.asJson,
      "picture" -> pic.asJson,
      "updated_at" -> 1700000000L.asJson
    )
    // 画像の URL は変わらないので、変わった時刻が版に付く
    val want = (s"改名-$tag", Option(email), Option(s"$pic?v=1700000000"))
    val others = List(s"nobody-$tag", s"agent:$tag")
    for {
      _ <- send(sub, renamed)
      _ <- now.map(assertEquals(_, want))
      _ <- send(sub, Json.obj())
      _ <- now.map(assertEquals(_, want, "無い値は今のまま"))
      _ <- send(sub, Json.obj("picture" -> pic.asJson, "updated_at" -> 1700000001L.asJson))
      _ <- now.map(assertEquals(_, want.copy(_3 = Some(s"$pic?v=1700000001")), "画像だけ変えたとき"))
      _ <- send(others.head, renamed) *> send(others.last, renamed)
      n <- (fr"select count(*) from app_user where" ++ col ++ fr"in (${others.head}, ${others.last})")
        .query[Long].unique.transact(xa)
    } yield assertEquals(n, 0L, "知らない人は作らない")
  }
}

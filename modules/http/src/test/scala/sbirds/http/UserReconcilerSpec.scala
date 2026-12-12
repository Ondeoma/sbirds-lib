package sbirds.http

import cats.effect.*
import io.circe.Json
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.client.Client
import sbirds.auth.{IdpDirectory, UserEventHandler}
import sbirds.devidp.FakeIdp

class UserReconcilerSpec extends CatsEffectSuite {

  private final class Recorder(log: Ref[IO, List[String]], failFor: Set[String] = Set.empty)
    extends UserEventHandler {
    private def rec(sub: String, s: String) =
      log.update(s :: _) *> IO.raiseWhen(failFor(sub))(new RuntimeException("DB が落ちた"))
    def revoked(sub: String, reason: String) = rec(sub, s"revoked $sub $reason")
    def restored(sub: String) = rec(sub, s"restored $sub")
  }

  /** 問い合わせの本文の subs を記録し、"r" で始まる人は revoked、"u" で始まる人は unknown、ほかは active を返す. */
  private def directory(batches: Ref[IO, List[Int]], failAt: Option[Int] = None): IdpDirectory = {
    val http = Client.fromHttpApp(HttpApp[IO] { req =>
      req.as[Json].flatMap { body =>
        val subs = body.hcursor.get[List[String]]("subs").getOrElse(Nil)
        batches.modify(bs => (bs :+ subs.size, bs.size)).map { n =>
          if failAt.contains(n) then Response[IO](Status.BadGateway)
          else
            Response[IO](Status.Ok).withEntity(Json.obj("users" -> Json.fromValues(subs.map { s =>
              val (st, extra) =
                if s.startsWith("r") then ("revoked", List("reason" -> Json.fromString("disabled")))
                else if s.startsWith("u") then ("unknown", Nil)
                else ("active", Nil)
              Json.obj(("sub" -> Json.fromString(s)) :: ("status" -> Json.fromString(st)) :: extra*)
            })))
        }
      }
    })
    new IdpDirectory(http, Some(FakeIdp.config))
  }

  test("revoked は revoked、active は restored、unknown は何もしない") {
    for {
      batches <- Ref.of[IO, List[Int]](Nil)
      log <- Ref.of[IO, List[String]](Nil)
      r <- new UserReconciler(directory(batches), IO.pure(List("a1", "r1", "u1", "a1")), new Recorder(log)).runOnce
      calls <- log.get
    } yield {
      assertEquals(calls.sorted, List("restored a1", "revoked r1 disabled"))
      assertEquals(r, UserReconciler.Result(revoked = 1, restored = 1, unknown = 1))
    }
  }

  test("500 件ずつ分けて問い合わせる") {
    val subs = List.tabulate(1201)(i => s"a$i")
    for {
      batches <- Ref.of[IO, List[Int]](Nil)
      log <- Ref.of[IO, List[String]](Nil)
      r <- new UserReconciler(directory(batches), IO.pure(subs), new Recorder(log)).runOnce
      bs <- batches.get
      calls <- log.get
    } yield {
      assertEquals(bs, List(500, 500, 201))
      assertEquals(r.restored, 1201)
      assertEquals(calls.size, 1201)
    }
  }

  private val unreachable = new IdpDirectory(
    Client[IO](_ => Resource.eval(IO.raiseError(new java.net.ConnectException("refused")))),
    Some(FakeIdp.config)
  )

  test("問い合わせが 1 つでも失敗（Left）したら、その回は handler を 1 度も呼ばない") {
    val subs = List.tabulate(1200)(i => if i % 2 == 0 then s"r$i" else s"a$i")
    for {
      batches <- Ref.of[IO, List[Int]](Nil)
      log <- Ref.of[IO, List[String]](Nil)
      r <- new UserReconciler(directory(batches, failAt = Some(2)), IO.pure(subs), new Recorder(log)).runOnce
      down <- new UserReconciler(unreachable, IO.pure(subs), new Recorder(log)).runOnce
      calls <- log.get
    } yield {
      assert(r.skipped)
      assert(down.skipped)
      assertEquals(calls, Nil)
    }
  }

  test("handler の失敗は数えて、ほかの人は続ける") {
    for {
      batches <- Ref.of[IO, List[Int]](Nil)
      log <- Ref.of[IO, List[String]](Nil)
      r <- new UserReconciler(directory(batches), IO.pure(List("r1", "r2", "a1")), new Recorder(log, Set("r1"))).runOnce
      calls <- log.get
    } yield {
      assertEquals(calls.size, 3)
      assertEquals(r, UserReconciler.Result(revoked = 1, restored = 1, failed = 1))
    }
  }

  test("optional: OIDC が無ければ、何もせずにすぐ終わる") {
    val never = Client[IO](_ => Resource.eval(IO.raiseError(new RuntimeException("問い合わせない"))))
    for {
      log <- Ref.of[IO, List[String]](Nil)
      lock = new sbirds.db.JobLock(
        doobie.Transactor.fromDriverManager[IO]("org.postgresql.Driver", "jdbc:none", "", "", None),
        "n"
      )
      _ <- UserReconciler.optional(None, never, lock, new Recorder(log))(IO.raiseError(new RuntimeException("読まない")))
        .timeout(scala.concurrent.duration.DurationInt(5).seconds)
      calls <- log.get
    } yield assertEquals(calls, Nil)
  }
}

package sbirds.db

import cats.effect.*
import cats.syntax.all.*
import munit.CatsEffectSuite

import java.util.UUID
import scala.concurrent.duration.*

class FeedLoopSpec extends CatsEffectSuite {

  test("起動前のものは渡さず、遅れて見えた番号も 1 回だけ渡す. 失敗しても続ける") {
    val (oldN, newN, user) = (UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    for {
      rows <- Ref[IO].of(List(1L, 2L))
      notes <- Ref[IO].of(List(oldN -> user))
      fail <- Ref[IO].of(false)
      errors <- Ref[IO].of(0)
      seen <- Ref[IO].of(List.empty[Long])
      told <- Ref[IO].of(List.empty[UUID])
      f <- FeedLoop.run[Long](
        5.millis,
        rows.get.map(_.max),
        (last, pending) =>
          fail.getAndSet(false).ifM(
            IO.raiseError(new Exception("db")),
            rows.get.map(_.filter(i => i > last || pending.contains(i)))
          ),
        identity,
        _ => notes.get
      )(es => seen.update(_ ++ es), us => told.update(_ ++ us), _ => errors.update(_ + 1)).start
      wait = (c: IO[Boolean]) => (IO.sleep(5.millis) *> c).iterateUntil(identity).timeout(5.seconds)
      _ <- IO.sleep(30.millis)
      _ <- seen.get.assertEquals(Nil)
      _ <- rows.update(_ :+ 5L) *> wait(seen.get.map(_ == List(5L)))
      _ <- fail.set(true) *> wait(errors.get.map(_ == 1))
      // 4 は後からコミットされた
      _ <- rows.update(_ :+ 4L) *> wait(seen.get.map(_ == List(5L, 4L)))
      _ <- notes.update(_ :+ (newN -> user)) *> wait(told.get.map(_ == List(user)))
      _ <- IO.sleep(30.millis)
      _ <- (seen.get, told.get).tupled.assertEquals((List(5L, 4L), List(user)))
      _ <- f.cancel
    } yield ()
  }
}

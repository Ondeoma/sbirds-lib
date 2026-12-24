package sbirds.http

import cats.effect.*
import cats.syntax.all.*
import munit.CatsEffectSuite

import java.util.UUID
import scala.concurrent.duration.*

class FeedHubSpec extends CatsEffectSuite {

  private val a = UUID.randomUUID()
  private val b = UUID.randomUUID()

  private def until(cond: IO[Boolean])
    : IO[Unit] = (IO.sleep(5.millis) *> cond).iterateUntil(identity).void.timeout(5.seconds)

  test("本人宛てはその人の接続だけに、ほかは全員に届く") {
    for {
      hub <- FeedHub[Int]()
      sa <- hub.subscribe(a).map(_.get)
      sb <- hub.subscribe(b).map(_.get)
      fa <- sa.take(2).compile.toList.start
      fb <- sb.take(1).compile.toList.start
      _ <- until(hub.users.map(_ == Set(a, b)))
      _ <- hub.publishTo(a, 1) *> hub.publish(2)
      _ <- fa.joinWithNever.timeout(5.seconds).assertEquals(List(1, 2))
      _ <- fb.joinWithNever.timeout(5.seconds).assertEquals(List(2))
      // 終わった接続は残らない
      _ <- hub.users.assertEquals(Set.empty[UUID])
    } yield ()
  }

  test("受け取らない接続があっても、配信は止まらない（あふれたら捨てる）") {
    for {
      hub <- FeedHub[Int](queueSize = 2)
      slow <- hub.subscribe(a).map(_.get)
      gate <- Deferred[IO, Unit]
      f <- slow.evalTap(_ => gate.get).compile.drain.start
      _ <- until(hub.users.map(_.contains(a)))
      _ <- (1 to 100).toList.traverse_(hub.publish).timeout(5.seconds)
      _ <- f.cancel
    } yield ()
  }

  test("利用者ごとの上限. 使わなかった購読は数えない") {
    for {
      hub <- FeedHub[Int](maxPerUser = 1)
      // 応答を作る途中でやめた（流れを動かさなかった）ものは、数に残らない
      _ <- hub.subscribe(a).replicateA_(5)
      s1 <- hub.subscribe(a).map(_.get)
      s2 <- hub.subscribe(a).map(_.get)
      f <- s1.compile.drain.start
      _ <- until(hub.users.map(_.contains(a)))
      _ <- hub.subscribe(a).map(o => assert(o.isEmpty))
      _ <- hub.subscribe(b).map(o => assert(o.isDefined))
      // 確かめた後で上限に達したものは、何も出さずに終わる
      _ <- s2.compile.toList.timeout(5.seconds).assertEquals(Nil)
      _ <- f.cancel
      _ <- hub.subscribe(a).map(o => assert(o.isDefined))
    } yield ()
  }
}

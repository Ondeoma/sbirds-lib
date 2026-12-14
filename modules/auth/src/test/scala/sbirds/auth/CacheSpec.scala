package sbirds.auth

import cats.effect.*
import munit.CatsEffectSuite

import scala.concurrent.duration.*

/** 短い間だけ覚える表（TtlCache）と、期限つきの値（TokenCache）. */
class CacheSpec extends CatsEffectSuite {

  test("TtlCache: ttl のあいだは覚え、forget・clear で読み直す") {
    val c = new TtlCache[String, Int](1.minute)
    for {
      n <- Ref.of[IO, Int](0)
      load = n.updateAndGet(_ + 1)
      a <- c.get("k")(load)
      b <- c.get("k")(load)
      _ <- c.forget("k")
      d <- c.get("k")(load)
      _ <- c.clear
      e <- c.get("k")(load)
    } yield assertEquals((a, b, d, e), (1, 1, 2, 3))
  }

  test("TtlCache: 忘れる前に読み始めた値は書き戻さない") {
    val c = new TtlCache[String, Int](1.minute)
    for {
      _ <- c.get("k")(c.forget("k").as(1))
      v <- c.get("k")(IO.pure(2))
    } yield assertEquals(v, 2)
  }

  test("TtlCache: 期限を過ぎたら読み直す・max を超えたらまとめて忘れる") {
    val c = new TtlCache[Int, Int](0.millis)
    val small = new TtlCache[Int, Int](1.minute, max = 2)
    for {
      a <- c.get(1)(IO.pure(1))
      b <- c.get(1)(IO.pure(2))
      _ <- small.get(1)(IO.pure(1)) *> small.get(2)(IO.pure(2)) *> small.get(3)(IO.pure(3))
      x <- small.get(1)(IO.pure(9))
    } yield assertEquals((a, b, x), (1, 2, 9))
  }

  test("TtlCache: lookup で覚えているものを選び、putAll でまとめて覚える") {
    val c = new TtlCache[String, Int](1.minute)
    for {
      _ <- c.putAll(Map("a" -> 1, "b" -> 2))
      m <- c.lookup(List("a", "c"))
      _ <- c.forgetWhere(_ == "a")
      m2 <- c.lookup(List("a", "b"))
    } yield assertEquals((m, m2), (Map("a" -> 1), Map("b" -> 2)))
  }

  test("TokenCache: 期限の margin 前まで使い回し、失敗は覚えない") {
    val c = new TokenCache[String, String](margin = 1.minute)
    for {
      now <- IO.realTime.map(_.toMillis)
      e <- c.get("k")(IO.pure(Left("だめ")))
      a <- c.get[String]("k")(IO.pure(Right(("t1", now + 3600000L))))
      b <- c.get[String]("k")(IO.pure(Right(("t2", now + 3600000L))))
      s <- c.get[String]("s")(IO.pure(Right(("s1", now + 30000L))))
      s2 <- c.get[String]("s")(IO.pure(Right(("s2", now + 3600000L))))
      _ <- c.forget(_ == "k")
      d <- c.getOrIssue("k")(IO.pure(("t3", 1.hour)))
    } yield assertEquals((e, a, b, s, s2, d), (Left("だめ"), Right("t1"), Right("t1"), Right("s1"), Right("s2"), "t3"))
  }
}

package sbirds.links

import cats.effect.*
import io.circe.{Encoder, Json}
import io.circe.syntax.*
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.headers.Accept

import java.util.UUID
import scala.concurrent.duration.*

/**
 * 貼られたリンク先の名前（ページのタイトル・ファイル名・タスクのタイトルなど）を、本人の連携のトークンでまとめて引く.
 * 引いた結果は ttl のあいだ覚える（見られないもの・無いものも「なし」として覚える）. K は ID の型、T は 1 件の名前.
 */
final class LinkTitles[K: Encoder, T](cache: Ref[IO, Map[(String, UUID, K), (Long, Option[T])]],
                                      ttl: FiniteDuration = 60.seconds,
                                      timeout: FiniteDuration = 10.seconds) {

  /**
   * ids の名前（ids の順. 引けなかったものは除く）. 連携していなければ NotConnected、トークンが失効していたら Expired
   * （LinkClient.call がトークンを消す）、相手が失敗を返したら Rejected・Unreachable.
   */
  def lookup(link: LinkClient, uid: UUID, ids: List[K], q: LinkTitles.Query[K, T]): IO[Either[LinkFailure, List[T]]] =
    IO.realTime.map(_.toMillis).flatMap { now =>
      cache.get.flatMap { m =>
        val known = ids.flatMap(id => m.get((link.provider, uid, id)).filter(_._1 > now).map(id -> _._2)).toMap
        val miss = ids.filterNot(known.contains)
        def answer(got: K => Option[T]) = ids.flatMap(id => known.get(id).flatten.orElse(got(id)))
        if (miss.isEmpty)
          link.connected(uid).map(c => if (c) Right(answer(_ => None)) else Left(LinkFailure.NotConnected))
        else {
          val req = Request[IO](Method.POST, link.api(q.path))
            .withEntity(Json.obj(q.requestKey -> miss.asJson))
            .putHeaders(Accept(MediaType.application.json))
          link.call(uid, req, timeout)(r =>
            r.as[Json].map(j => j.hcursor.downField(q.listKey).as[List[Json]].getOrElse(Nil).flatMap(q.parse))
          ).flatMap {
            case Left(f) => IO.pure(Left(f))
            case Right(ts) =>
              val byId = ts.map(t => q.idOf(t) -> t).toMap
              val until = now + ttl.toMillis
              cache.update(c =>
                (c ++ miss.map(id => (link.provider, uid, id) -> (until, byId.get(id)))).filter(_._2._1 > now)
              ).as(Right(answer(byId.get)))
          }
        }
      }
    }

  /** 連携し直した・やめたときに、その人の覚えを捨てる. */
  def forget(provider: String, uid: UUID): IO[Unit] =
    cache.update(_.filterNot(e => e._1._1 == provider && e._1._2 == uid))
}

object LinkTitles {

  /** 問い合わせの API（POST. 本文は {requestKey: [ID…]}）、応答の配列の名前、1 件の読み方、1 件の ID. */
  final case class Query[K, T](path: String,
                               requestKey: String,
                               listKey: String,
                               parse: Json => Option[T],
                               idOf: T => K)

  def create[K: Encoder, T]: IO[LinkTitles[K, T]] =
    Ref.of[IO, Map[(String, UUID, K), (Long, Option[T])]](Map.empty).map(new LinkTitles[K, T](_))
}

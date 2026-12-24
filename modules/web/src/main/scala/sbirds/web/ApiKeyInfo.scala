package sbirds.web

import io.circe.syntax.*
import io.circe.{Decoder, Json}
import sbirds.shared.Timestamp

import scala.concurrent.Future
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js

/** API キー（一覧の 1 つ. 秘密の値は入れない）. */
final case class ApiKeyInfo(id: String,
                            name: String,
                            prefix: String,
                            scopes: List[String],
                            createdAt: Timestamp,
                            expiresAt: Option[Timestamp],
                            lastUsedAt: Option[Timestamp]) derives Decoder

/** スコープを選べる API キーの一覧・発行・失効（parts/ApiKeys.st が使う）. base は一覧と発行の URL（失効は base/{id}）. */
object ApiKeyInfo {

  private object Api extends ApiBase

  def list(base: String): Future[List[ApiKeyInfo]] = Api.get[List[ApiKeyInfo]](base)

  /** 発行する（days が None なら無期限）. 秘密の値（今だけ見られる）を返す. */
  def create(base: String, name: String, scopes: List[String], days: Option[Int]): Future[String] =
    Api.post[Json](
      base,
      Json.obj("name" -> name.asJson, "scopes" -> scopes.asJson, "expiresInDays" -> days.asJson)
    ).map(_.hcursor.get[String]("key").fold(e => throw ApiError(0, e.getMessage), identity))

  def revoke(base: String, id: String): Future[Unit] = Api.delete(s"$base/${Api.seg(id)}")

  /** 有効期限の表示と、付ける badge のクラス（過ぎた・14日以内なら知らせる）. */
  def expiry(e: Option[Timestamp]): (String, String) = e match {
    case None => ("無期限", "")
    case Some(t) =>
      val d = (t.toDate.getTime() - js.Date.now()) / 86400000.0
      if (d < 0) ("期限切れ", "badge danger")
      else if (d < 14) (s"あと ${math.ceil(d).toInt} 日", "badge warn")
      else (Dates.dateTime(t), "")
  }
}

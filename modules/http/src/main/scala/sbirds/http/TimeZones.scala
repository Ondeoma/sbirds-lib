package sbirds.http

import java.time.ZoneId

/** タイムゾーン（利用者・サービスの設定の名前から）. */
object TimeZones {

  /** 既定のタイムゾーンの名前. */
  val Default = "Asia/Tokyo"

  val DefaultZone: ZoneId = ZoneId.of(Default)

  /** 名前のタイムゾーン（読めなければ既定）. */
  def of(tz: String): ZoneId = scala.util.Try(ZoneId.of(tz)).getOrElse(DefaultZone)
}

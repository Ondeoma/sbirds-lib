package sbirds.storage

/** clamd につながらないときの扱い. Reject: 保存を断る（503）. Allow: 調べずに保存する（ログに残す）. */
enum OnScanFail {
  case Reject, Allow
}

/** ウイルスチェックの設定. */
final case class ScanConfig(host: String, port: Int, onFail: OnScanFail, maxBytes: Long)

object ScanConfig {
  val DefaultMaxMb: Long = 100

  /**
   * 環境変数から読む. CLAMAV がなければ None（調べない）.
   *  - CLAMAV: clamd の host:port
   *  - CLAMAV_ON_FAIL: reject（既定）か allow
   *  - CLAMAV_MAX_MB: これより大きいファイルは調べない（既定 100. clamd の StreamMaxLength 以下にする）
   */
  def fromEnv(get: String => Option[String], defaultOnFail: OnScanFail = OnScanFail.Reject)
    : Either[String, Option[ScanConfig]] = {
    def opt(n: String) = get(n).map(_.trim).filter(_.nonEmpty)
    opt("CLAMAV") match {
      case None => Right(None)
      case Some(v) =>
        for {
          hp <- v.split(':') match {
            case Array(h, p) if h.nonEmpty && p.toIntOption.exists(n => n > 0 && n < 65536) => Right((h, p.toInt))
            case _ => Left("CLAMAV は host:port で指定してください")
          }
          onFail <- opt("CLAMAV_ON_FAIL").map(_.toLowerCase) match {
            case None => Right(defaultOnFail)
            case Some("reject") => Right(OnScanFail.Reject)
            case Some("allow") => Right(OnScanFail.Allow)
            case Some(_) => Left("CLAMAV_ON_FAIL は reject か allow で指定してください")
          }
          maxMb <- opt("CLAMAV_MAX_MB") match {
            case None => Right(DefaultMaxMb)
            case Some(s) => s.toLongOption.filter(n => n > 0 && n <= 4096).toRight("CLAMAV_MAX_MB は 1〜4096 で指定してください")
          }
        } yield Some(ScanConfig(hp._1, hp._2, onFail, maxMb * 1024 * 1024))
    }
  }
}

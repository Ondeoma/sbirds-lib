package sbirds.http

import cats.effect.IO
import org.http4s.*
import org.http4s.headers.{Authorization, Location}

/** 要求・応答の小さな部品（*Routes の外でも使えるもの）. */
object HttpParts {

  /** クエリのパラメータ（前後の空白を除き、空なら無いものとして扱う）. */
  def param(req: Request[IO], k: String): Option[String] = req.params.get(k).map(_.trim).filter(_.nonEmpty)

  /** `Authorization: Bearer <値>` の値（形の確認〈接頭辞など〉は各サービスで）. */
  def bearer(req: Request[IO]): Option[String] =
    req.headers.get[Authorization].collect { case Authorization(Credentials.Token(AuthScheme.Bearer, t)) => t }

  /**
   * 302 の応答. noStore なら Cache-Control: no-store を付ける.
   * lenient なら、URL として読めない行き先を / にする（SafePath.of を通した % 入りのパスなど）. そうでなければ読めない行き先は例外.
   */
  def redirect(to: String,
               cookie: Option[ResponseCookie] = None,
               noStore: Boolean = false,
               lenient: Boolean = false): Response[IO] = {
    val uri = if lenient then Uri.fromString(to).getOrElse(Uri(path = Uri.Path.Root)) else Uri.unsafeFromString(to)
    val r0 = Response[IO](Status.Found).putHeaders(Location(uri))
    val r = if noStore then r0.putHeaders("Cache-Control" -> "no-store") else r0
    cookie.fold(r)(r.addCookie)
  }
}

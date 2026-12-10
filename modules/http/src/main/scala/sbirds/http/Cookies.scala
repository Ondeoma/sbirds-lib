package sbirds.http

import cats.effect.IO
import org.http4s.*

/** Cookie の組み立て. */
object Cookies {

  /** HttpOnly の Cookie（https なら Secure. 既定は SameSite=Lax・path=/）. 消すときは value = ""・maxAge = 0. */
  def httpOnly(name: String,
               value: String,
               maxAge: Long,
               secure: Boolean,
               path: String = "/",
               sameSite: SameSite = SameSite.Lax): ResponseCookie =
    ResponseCookie(
      name,
      value,
      maxAge = Some(maxAge),
      path = Some(path),
      httpOnly = true,
      secure = secure,
      sameSite = Some(sameSite)
    )

  /** 要求の Cookie の値. */
  def value(req: Request[IO], name: String): Option[String] = req.cookies.find(_.name == name).map(_.content)
}

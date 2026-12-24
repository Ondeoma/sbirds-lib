package sbirds.http

import cats.effect.IO
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import sbirds.db.RecentEmojiStore
import sbirds.shared.RecentEmojiReq

import java.util.UUID

/**
 * 最近使った絵文字（絵文字の選択画面の「最近」. 利用者ごとにサーバーに覚え、端末をまたいで同じものを出す）.
 * 画面（sbirds.web.RecentEmojis）だけが使うので、ログインした画面からだけ受け付ける（API キーでは使わない）.
 * {{{
 * final class RecentEmojiRoutes(store: RecentEmojiStore, …) extends RecentEmojiEndpoints(store) with RouteSupport {
 *   protected def signedIn(req: Request[IO])(f: UUID => IO[Response[IO]]) = sessionOnly(req)(s => f(s.user.id))
 * }
 * }}}
 */
abstract class RecentEmojiEndpoints(store: RecentEmojiStore) extends RouteHelpers {

  /** ログインした画面からの要求だけを、その人の ID で処理する. */
  protected def signedIn(req: Request[IO])(f: UUID => IO[Response[IO]]): IO[Response[IO]]

  val routes: HttpRoutes[IO] = HttpRoutes.of[IO] {
    case req @ GET -> Root / "api" / "me" / "recent-emojis" => signedIn(req)(id => store.list(id).flatMap(Ok(_)))
    case req @ POST -> Root / "api" / "me" / "recent-emojis" => postRecentEmojis(req)
  }

  /** 使った絵文字を先頭に置くか、端末に覚えていた分をサーバーの分の後ろに足して、今の並びを返す. */
  private def postRecentEmojis(req: Request[IO]): IO[Response[IO]] =
    signedIn(req)(id => body[RecentEmojiReq](req)(r => store.update(id, r).flatMap(Ok(_))))
}

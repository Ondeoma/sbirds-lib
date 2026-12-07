package sbirds.auth

import cats.effect.*
import cats.syntax.all.*
import io.circe.Json
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import org.http4s.client.Client
import org.http4s.headers.Authorization

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import scala.concurrent.duration.*

/** IdP（sruru）に登録された、そのサービスを使える人. sub はそのサービスのログインのときと同じ値. */
final case class IdpUser(sub: String, name: String, email: Option[String])

/**
 * sruru の利用者を探す（`GET {issuer}/api/directory/users`. クライアントの認証は OIDC のクライアント ID・シークレットの Basic）.
 * まだ一度もログインしたことのない人を、メンバーへの追加・共有の相手として選べるようにするために使う:
 * 探す前に `preload` で見つかった人をサービスの利用者として先に登録し（`on conflict (sub) do nothing`）、それからサービスの DB を探す.
 * ログインしたときは、同じ sub の行が使われる.
 * sruru 以外の IdP・つながらないとき・遅いとき（`timeout`）は空（サービスの DB にいる人だけが候補になる）.
 */
final class IdpDirectory(http: Client[IO], oidc: Option[OidcConfig], timeout: FiniteDuration = 3.seconds) {

  private def enc(s: String) = URLEncoder.encode(s, StandardCharsets.UTF_8)

  def search(q: String, limit: Int = 10): IO[List[IdpUser]] =
    oidc.filter(_ => q.trim.nonEmpty).fold(IO.pure(List.empty[IdpUser])) { c =>
      val uri = Uri.unsafeFromString(c.issuer.stripSuffix("/") + "/api/directory/users")
        .withQueryParam("q", q.trim).withQueryParam("limit", limit)
      val req = Request[IO](Method.GET, uri)
        .putHeaders(Authorization(BasicCredentials(enc(c.clientId), enc(c.clientSecret))))
      http.run(req).use { r =>
        if r.status.isSuccess then r.as[Json].map(IdpDirectory.parse) else IO.pure(Nil)
      }.timeout(timeout).handleError(_ => Nil)
    }

  /** q で探して見つかった人を register で先に登録する. 登録の失敗は飛ばす（検索そのものは止めない）. */
  def preload(q: String, limit: Int = 10)(register: IdpUser => IO[Unit]): IO[Unit] =
    search(q, limit).flatMap(_.traverse_(u => register(u).attempt.void))
}

object IdpDirectory {

  /** 何もしない（OIDC を使わないときや、テスト）. */
  def none: IdpDirectory = new IdpDirectory(Client[IO](_ => Resource.never), None)

  private[auth] def parse(j: Json): List[IdpUser] =
    j.hcursor.downField("users").as[List[Json]].getOrElse(Nil).flatMap { u =>
      val h = u.hcursor
      for {
        sub <- h.get[String]("sub").toOption.filter(_.nonEmpty)
        name <- h.get[String]("name").toOption
      } yield IdpUser(sub, name, h.get[Option[String]]("email").toOption.flatten)
    }
}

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

/** IdP（sruru）での利用者の状態（照らし合わせ `IdpDirectory.status` の結果）. */
enum IdpStatus {

  /** 有効で、このサービスを使えて、同意がある. */
  case Active

  /** いるが、使えない（reason は知らせの `UserEvents.Reasons` と同じ値）. */
  case Revoked(reason: String)

  /** その sub の人が見つからない（削除・sub の作り方の変更など. 受け手は何もしない）. */
  case Unknown
}

/**
 * sruru の利用者を探す（`GET {issuer}/api/directory/users`. クライアントの認証は OIDC のクライアント ID・シークレットの Basic）.
 * まだ一度もログインしたことのない人を、メンバーへの追加・共有の相手として選べるようにするために使う:
 * 探す前に `preload` で見つかった人をサービスの利用者として先に登録し（`on conflict (sub) do nothing`）、それからサービスの DB を探す.
 * ログインしたときは、同じ sub の行が使われる.
 * sruru 以外の IdP・つながらないとき・遅いとき（`timeout`）は空（サービスの DB にいる人だけが候補になる）.
 * 使えなくなった人の照らし合わせ（`status`）は、失敗を Left で返す（空と区別する）.
 */
final class IdpDirectory(http: Client[IO],
                         oidc: Option[OidcConfig],
                         timeout: FiniteDuration = 3.seconds,
                         statusTimeout: FiniteDuration = 30.seconds) {

  private def enc(s: String) = URLEncoder.encode(s, StandardCharsets.UTF_8)

  private def request(c: OidcConfig, method: Method, path: String): Request[IO] =
    Request[IO](method, Uri.unsafeFromString(c.issuer.stripSuffix("/") + path))
      .putHeaders(Authorization(BasicCredentials(enc(c.clientId), enc(c.clientSecret))))

  def search(q: String, limit: Int = 10): IO[List[IdpUser]] =
    oidc.filter(_ => q.trim.nonEmpty).fold(IO.pure(List.empty[IdpUser])) { c =>
      val base = request(c, Method.GET, "/api/directory/users")
      val req = base.withUri(base.uri.withQueryParam("q", q.trim).withQueryParam("limit", limit))
      http.run(req).use { r =>
        if r.status.isSuccess then r.as[Json].map(IdpDirectory.parse) else IO.pure(Nil)
      }.timeout(timeout).handleError(_ => Nil)
    }

  /**
   * sruru のグループを名前の一部で探す（`GET {issuer}/api/directory/groups`）. 名前は groups クレームと同じ.
   * まだメンバーのだれもログインしていない（サービスの側にない）グループを、共有の相手に選べるようにするために使う.
   * 失敗・時間切れは search と同じく空.
   */
  def searchGroups(q: String, limit: Int = 10): IO[List[String]] =
    oidc.filter(_ => q.trim.nonEmpty).fold(IO.pure(List.empty[String])) { c =>
      val base = request(c, Method.GET, "/api/directory/groups")
      val req = base.withUri(base.uri.withQueryParam("q", q.trim).withQueryParam("limit", limit))
      http.run(req).use { r =>
        if r.status.isSuccess then r.as[Json].map(IdpDirectory.parseGroups) else IO.pure(Nil)
      }.timeout(timeout).handleError(_ => Nil)
    }

  /**
   * 利用者の状態を問い合わせる（`POST {issuer}/api/directory/status`. 本文は `{"subs":[...]}`. 1 回 `IdpDirectory.MaxStatusBatch` 件まで）.
   * search と違い、失敗を空と混ぜない: OIDC なし・つながらない・2xx 以外・時間切れ（statusTimeout）・応答の形の誤りは Left.
   * Right には問い合わせた sub のうち、応答にあったものだけが入る.
   */
  def status(subs: List[String]): IO[Either[Throwable, Map[String, IdpStatus]]] = {
    val asked = subs.distinct
    oidc match {
      case None => IO.pure(Left(new IllegalStateException("OIDC が設定されていないので、IdP に問い合わせられません")))
      case Some(_) if asked.isEmpty => IO.pure(Right(Map.empty))
      case Some(_) if asked.size > IdpDirectory.MaxStatusBatch =>
        IO.pure(Left(new IllegalArgumentException(s"一度に問い合わせられるのは ${IdpDirectory.MaxStatusBatch} 件までです")))
      case Some(c) =>
        val req = request(c, Method.POST, "/api/directory/status").withEntity(Json.obj("subs" -> Json.fromValues(
          asked.map(Json.fromString)
        )))
        http.run(req).use { r =>
          if r.status.isSuccess then
            r.as[Json].flatMap(j => IO.fromEither(IdpDirectory.parseStatus(j).leftMap(new RuntimeException(_))))
          else IO.raiseError(new RuntimeException(s"directory/status: HTTP ${r.status.code}"))
        }.timeout(statusTimeout).map(_.view.filterKeys(asked.toSet).toMap).attempt
    }
  }

  /**
   * アイコンの連携の設定（`GET {issuer}/api/directory/settings` の avatarSync. sruru のアプリの設定）.
   * OIDC なしは Some(false). つながらない・2xx 以外・時間切れ・形の誤りは None（呼び手は前の値のままにする）.
   */
  def avatarSync: IO[Option[Boolean]] =
    oidc.fold(IO.pure(Option(false))) { c =>
      http.run(request(c, Method.GET, "/api/directory/settings")).use { r =>
        if r.status.isSuccess then r.as[Json].map(_.hcursor.get[Boolean]("avatarSync").toOption) else IO.pure(None)
      }.timeout(timeout).handleError(_ => None)
    }

  /**
   * 利用者の上げたアイコンを、その人の sruru のアイコンにする（`PUT {issuer}/api/directory/avatar?sub=`. 本文は画像）.
   * sruru でアイコンの連携を有効にしたアプリだけが使える. 失敗は Left（sruru の文言か、HTTP の状態）.
   */
  def putAvatar(sub: String, image: Array[Byte], contentType: String): IO[Either[String, Unit]] =
    avatarCall(sub, Method.PUT)(r =>
      // 本文は画像のバイト列のまま（circe の符号化に拾われないように、エンコーダを明示する）
      r.withEntity(image)(using EntityEncoder.byteArrayEncoder).putHeaders(
        org.http4s.headers.`Content-Type`(MediaType.parse(contentType).getOrElse(
          MediaType.application.`octet-stream`
        ))
      )
    )

  /** その人の sruru のアイコンを外す（`DELETE {issuer}/api/directory/avatar?sub=`）. */
  def deleteAvatar(sub: String): IO[Either[String, Unit]] = avatarCall(sub, Method.DELETE)(identity)

  private def avatarCall(sub: String, method: Method)(f: Request[IO] => Request[IO]): IO[Either[String, Unit]] =
    oidc match {
      case None => IO.pure(Left("OIDC が設定されていないので、IdP にアイコンを送れません"))
      case Some(c) =>
        val base = request(c, method, "/api/directory/avatar")
        http.run(f(base.withUri(base.uri.withQueryParam("sub", sub)))).use { r =>
          if r.status.isSuccess then IO.pure(Right(()))
          else
            r.as[Json].map(j =>
              j.hcursor.get[String]("message").orElse(j.hcursor.get[String]("error")).toOption
            ).handleError(_ => None).map(m => Left(m.getOrElse(s"HTTP ${r.status.code}")))
        }.timeout(statusTimeout).handleError(e => Left(e.toString))
    }

  /** q で探して見つかった人を register で先に登録する. 登録の失敗は飛ばす（検索そのものは止めない）. */
  def preload(q: String, limit: Int = 10)(register: IdpUser => IO[Unit]): IO[Unit] =
    search(q, limit).flatMap(_.traverse_(u => register(u).attempt.void))

  /** q で探して見つかったグループの名前を register で先に登録する（失敗は飛ばす）. */
  def preloadGroups(q: String, limit: Int = 10)(register: List[String] => IO[Unit]): IO[Unit] =
    searchGroups(q, limit).flatMap(ns => if ns.isEmpty then IO.unit else register(ns).attempt.void)
}

object IdpDirectory {

  /** 何もしない（OIDC を使わないときや、テスト）. */
  def none: IdpDirectory = new IdpDirectory(Client[IO](_ => Resource.never), None)

  /** status で一度に問い合わせられる件数. */
  val MaxStatusBatch = 500

  /** `{"users":[{"sub","status","reason"?}]}` を読む. 知らない status・revoked の reason なしは形の誤り. */
  private[auth] def parseStatus(j: Json): Either[String, Map[String, IdpStatus]] =
    j.hcursor.downField("users").as[List[Json]].leftMap(_ => "directory/status: users がありません").flatMap {
      _.traverse { u =>
        val h = u.hcursor
        for {
          sub <- h.get[String]("sub").toOption.filter(_.nonEmpty).toRight("directory/status: sub がありません")
          st <- h.get[String]("status").leftMap(_ => s"directory/status: status がありません（$sub）")
          v <- st match {
            case "active" => Right(IdpStatus.Active)
            case "unknown" => Right(IdpStatus.Unknown)
            case "revoked" =>
              h.get[String]("reason").leftMap(_ => s"directory/status: reason がありません（$sub）").map(IdpStatus.Revoked(_))
            case other => Left(s"directory/status: 知らない status です（$other）")
          }
        } yield sub -> v
      }.map(_.toMap)
    }

  private[auth] def parseGroups(j: Json): List[String] =
    j.hcursor.downField("groups").as[List[Json]].getOrElse(Nil).flatMap(_.hcursor.get[String]("name").toOption)
      .filter(_.nonEmpty)

  private[auth] def parse(j: Json): List[IdpUser] =
    j.hcursor.downField("users").as[List[Json]].getOrElse(Nil).flatMap { u =>
      val h = u.hcursor
      for {
        sub <- h.get[String]("sub").toOption.filter(_.nonEmpty)
        name <- h.get[String]("name").toOption
      } yield IdpUser(sub, name, h.get[Option[String]]("email").toOption.flatten)
    }
}

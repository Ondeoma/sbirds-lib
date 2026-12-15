package sbirds.http

import cats.effect.*
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import io.circe.Json
import io.circe.syntax.*
import org.http4s.*
import org.http4s.circe.CirceEntityCodec.*
import sbirds.auth.{ApiKeys, Crypto}
import sbirds.db.AgentSql
import sbirds.shared.*

import java.time.Instant
import java.util.UUID

/**
 * 管理画面の「エージェント」の API（エージェント専用アカウントの作成・名前の変更・止める・キーの発行と失効）.
 * キーは参照のみで発行し、値は作ったときの応答で一度だけ返す（保存するのはハッシュだけ）.
 * 管理者の画面のセッションだけで使う（[[AgentAdminRoutes.Host.admin]] で確かめる. API キーからは管理させない）.
 * {{{
 * new AgentAdminRoutes(new AgentAdminRoutes.Host[AuthSession] { … }).routes
 * }}}
 */
final class AgentAdminRoutes[A](host: AgentAdminRoutes.Host[A]) extends RouteHelpers {

  protected def bodyInvalid: ErrorCode = host.codes.bodyInvalid

  val routes: HttpRoutes[IO] = HttpRoutes.of[IO] {
    case req @ GET -> Root / "api" / "admin" / "agents" => list(req)
    case req @ POST -> Root / "api" / "admin" / "agents" => create(req)
    case req @ PATCH -> Root / "api" / "admin" / "agents" / UuidVar(id) => update(req, id)
    case req @ POST -> Root / "api" / "admin" / "agents" / UuidVar(id) / "keys" => issueKey(req, id)
    case req @ DELETE -> Root / "api" / "admin" / "agents" / UuidVar(id) / "keys" / UuidVar(kid) =>
      revokeKey(req, id, kid)
  }

  private def tx[B](c: ConnectionIO[B]): IO[B] = c.transact(host.xa)
  private def codes = host.codes

  private def list(req: Request[IO]): IO[Response[IO]] =
    host.admin(req)(_ => tx(host.sql.list).flatMap(Ok(_)))

  private def create(req: Request[IO]): IO[Response[IO]] =
    host.admin(req)(a =>
      body[CreateAgentReq](req)(r =>
        AgentAccounts.validName(r.name) match {
          case Left(m) => err(codes.nameInvalid, m)
          case Right(name) =>
            tx(host.sql.create(name)).flatMap(id =>
              host.audit(a, "agent.create", id, Json.obj("name" -> name.asJson)) *> one(id).flatMap(Created(_))
            )
        }
      )
    )

  private def update(req: Request[IO], id: UUID): IO[Response[IO]] =
    host.admin(req)(a =>
      body[UpdateAgentReq](req)(r =>
        r.name.traverse(AgentAccounts.validName) match {
          case Left(m) => err(codes.nameInvalid, m)
          case Right(name) =>
            tx(host.sql.update(id, name, r.disabled)).ifM(
              host.audit(a, "agent.update", id, UpdateAgentReq(name, r.disabled).asJson) *> host.changed(id) *>
                one(id).flatMap(Ok(_)),
              err(codes.notFound)
            )
        }
      )
    )

  private def issueKey(req: Request[IO], id: UUID): IO[Response[IO]] =
    host.admin(req)(a =>
      body[CreateAgentKeyReq](req)(r =>
        AgentAccounts.validKeyName(r.name) match {
          case Left(m) => err(codes.nameInvalid, m)
          case Right(name) =>
            tx(host.sql.exists(id)).ifM(
              tx(host.sql.active(id)).ifM(
                {
                  val (key, prefix) = host.apiKeys.generate()
                  val exp = AgentAdminRoutes.expiry(r.expiresInDays, host.maxKeyDays, Instant.now())
                  tx(host.sql.insertKey(id, name, prefix, Crypto.sha256(key), exp)).flatMap(info =>
                    host.audit(a, "agent.key.create", id, Json.obj("key" -> info.id.asJson, "name" -> name.asJson)) *>
                      Created(CreatedAgentKeyDto(key, info))
                  )
                },
                err(codes.keyForDisabled)
              ),
              err(codes.notFound)
            )
        }
      )
    )

  private def revokeKey(req: Request[IO], id: UUID, kid: UUID): IO[Response[IO]] =
    host.admin(req)(a =>
      tx(host.sql.revokeKey(id, kid)).ifM(
        host.audit(a, "agent.key.revoke", id, Json.obj("key" -> kid.asJson)) *> host.changed(id) *> NoContent(),
        err(codes.keyNotFound)
      )
    )

  private def one(id: UUID): IO[AgentAccountDto] =
    tx(host.sql.list).flatMap(_.find(_.id == id).liftTo[IO](AppError(codes.notFound)))
}

object AgentAdminRoutes {

  /** サービスごとのエラーコード（各サービスの ErrorCode に足したもの）. */
  final case class Codes(bodyInvalid: ErrorCode,
                         notFound: ErrorCode,
                         nameInvalid: ErrorCode,
                         keyNotFound: ErrorCode,
                         keyForDisabled: ErrorCode)

  /** サービスごとの部分. A は管理者のセッション. */
  trait Host[A] {
    def xa: Transactor[IO]
    def sql: AgentSql
    def apiKeys: ApiKeys
    def codes: Codes

    /** 管理者の画面のセッション（Cookie）のときだけ f を呼ぶ（API キー・管理者でない人は、サービスのエラーの応答）. */
    def admin(req: Request[IO])(f: A => IO[Response[IO]]): IO[Response[IO]]

    /** 監査ログに書く（agent は対象の専用アカウント）. */
    def audit(a: A, action: String, agent: UUID, detail: Json): IO[Unit]

    /** キーの期限の上限（日. 期限なしを許さないサービスは Some. 指定が無ければこの日数）. */
    def maxKeyDays: Option[Int] = None

    /** 止めた・キーを失効させたあと（覚えたセッションなどを捨てる）. */
    def changed(agent: UUID): IO[Unit] = IO.unit
  }

  /** キーの期限. 指定（日）が無い・0 以下なら上限（上限も無ければ期限なし）、上限を超えれば上限. */
  def expiry(days: Option[Int], max: Option[Int], now: Instant): Option[Instant] =
    days.filter(_ > 0).fold(max)(d => Some(max.fold(d)(d.min))).map(d => now.plusSeconds(d.toLong * 86400))
}

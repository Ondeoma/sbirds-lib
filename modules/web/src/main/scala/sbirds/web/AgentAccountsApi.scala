package sbirds.web

import io.circe.syntax.*
import sbirds.shared.*

import scala.concurrent.Future

/** エージェント専用アカウントの管理（parts/AgentAccountsAdmin.st が使う. 各サービスの /api/admin/agents）. */
object AgentAccountsApi {

  // 401 はログイン画面へ（ApiBase の既定のまま）
  private object Api extends ApiBase

  def list(): Future[List[AgentAccountDto]] = Api.get[List[AgentAccountDto]]("/api/admin/agents")

  def create(name: String): Future[AgentAccountDto] =
    Api.post[AgentAccountDto]("/api/admin/agents", CreateAgentReq(name).asJson)

  def update(id: java.util.UUID, r: UpdateAgentReq): Future[AgentAccountDto] =
    Api.patch[AgentAccountDto](s"/api/admin/agents/${Api.seg(id)}", r.asJson)

  /** キーを発行する（days が None なら、サービスの既定の期限）. 秘密の値（今だけ見られる）を返す. */
  def issueKey(id: java.util.UUID, name: String, days: Option[Int]): Future[CreatedAgentKeyDto] =
    Api.post[CreatedAgentKeyDto](s"/api/admin/agents/${Api.seg(id)}/keys", CreateAgentKeyReq(name, days).asJson)

  def revokeKey(id: java.util.UUID, key: java.util.UUID): Future[Unit] =
    Api.delete(s"/api/admin/agents/${Api.seg(id)}/keys/${Api.seg(key)}")
}

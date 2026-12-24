package sbirds.web

import io.circe.Json
import sbirds.shared.Timestamp

/**
 * 監査ログの表（parts/AuditTable.st）の 1 行. 各サービスの AuditDto から作る.
 * @param action 操作（"secret.read" など. 「.」の前が種類で、表の絞り込みに使う）
 * @param label  操作の日本語の名前
 */
final case class AuditRow(id: Long,
                          at: Timestamp,
                          actor: String,
                          via: String,
                          action: String,
                          label: String,
                          target: String,
                          detail: String) {

  def kind: String = action.takeWhile(_ != '.')

  /** 目立たせる操作（消す・失効させる・断った）. */
  def danger: Boolean = action.endsWith(".delete") || action.endsWith(".revoke") || action == "auth.denied"
}

object AuditRow {

  /**
   * 詳細（JSON のオブジェクト）を読める形にする. known は知っている項目の表し方（空文字にすると出さない）、
   * それ以外は「項目: 値」で出す. hide の項目は出さない.
   */
  def detail(json: Json, hide: Set[String] = Set.empty)(known: PartialFunction[(String, Json), String]): String =
    json.asObject.fold("")(_.toList.filterNot((k, _) => hide(k)).map { (k, v) =>
      known.applyOrElse((k, v), _ => s"$k: ${text(v).take(80)}")
    }.filter(_.nonEmpty).mkString("・"))

  /** 値の文字（文字列はそのまま、ほかは JSON）. */
  def text(v: Json): String = v.asString.getOrElse(v.noSpaces)
}

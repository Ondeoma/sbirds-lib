package sbirds.shared

import io.circe.{Decoder, Encoder}

import java.util.UUID

/**
 * 個人の API トークン（GET /api/tokens の 1 つ. 秘密の値は入れない）. 日時は UTC の ISO 8601.
 * oauthClient があれば、OAuth の認可で発行した連携のトークン.
 */
final case class ApiTokenDto(id: UUID,
                             name: String,
                             prefix: String,
                             scope: String,
                             createdAt: String,
                             expiresAt: Option[String],
                             lastUsedAt: Option[String],
                             oauthClient: Option[String] = None) derives Encoder.AsObject, Decoder

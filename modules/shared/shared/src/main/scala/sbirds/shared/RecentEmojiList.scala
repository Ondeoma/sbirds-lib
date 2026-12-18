package sbirds.shared

import io.circe.*
import io.circe.derivation.{Configuration, ConfiguredDecoder}

/**
 * 最近使った絵文字の並び（新しい順に Max 個まで）. 絵文字 1 つか、カスタム絵文字の ":名前:" だけを覚える.
 * 画面（sbirds.web.RecentEmojis）とサーバー（sbirds.db.RecentEmojiStore）で同じ規則を使う.
 */
object RecentEmojiList {

  val Max = 24

  /** カスタム絵文字の ":名前:"（名前は半角の英小文字・数字・_ + - の 2〜32 文字）. */
  val CustomPattern = "^:[a-z0-9_+-]{2,32}:$"

  def valid(e: String): Boolean = e.matches(CustomPattern) || Emoji.isOne(e)

  /** 使ったものを先頭に置く. */
  def push(list: List[String], e: String): List[String] = clean(e :: list)

  /** 2 つの並びを合わせる（first を先に. 端末に覚えていた分をサーバーの分の後ろに足すときなど）. */
  def merge(first: List[String], second: List[String]): List[String] = clean(first ++ second)

  /** 覚えられないものと重なりを除き、Max 個にする. */
  def clean(list: List[String]): List[String] = list.filter(valid).distinct.take(Max)
}

/** POST /api/me/recent-emojis の本文. emoji があれば先頭に置き、無ければ emojis（端末に覚えていた分）をサーバーの分の後ろに足す. */
final case class RecentEmojiReq(emoji: Option[String] = None, emojis: List[String] = Nil) derives Encoder.AsObject

object RecentEmojiReq {
  private given Configuration = Configuration.default.withDefaults
  given Decoder[RecentEmojiReq] = ConfiguredDecoder.derived[RecentEmojiReq]
}

package sbirds.web

import scala.scalajs.js

/**
 * 絵文字を日本語・英語の名前で探す（parts/EmojiPicker.st が使う）. 名前は Unicode CLDR の注釈（EmojiNameData）.
 * 大文字・小文字、全角・半角、カタカナ・ひらがなの違いは見ない. 空白で区切った語は、すべてに当たるものだけを出す.
 */
object EmojiSearch {

  private final case class Entry(emoji: String, ja: String, en: String, keys: Array[String])

  // 初めて探したときに読む
  private lazy val entries: Vector[Entry] =
    EmojiNameData.chunks.iterator.flatMap(_.split('\n')).flatMap { line =>
      line.split('\t') match {
        case Array(e, ja, en, keys) => Some(Entry(e, ja, en, keys.split('|').map(normalize)))
        case _ => None
      }
    }.toVector

  private lazy val byEmoji: Map[String, Entry] = entries.map(e => e.emoji -> e).toMap

  /** 比べる形にする（NFKC・小文字・カタカナをひらがなに）. */
  def normalize(s: String): String = {
    val n = s.asInstanceOf[js.Dynamic].normalize("NFKC").asInstanceOf[String].toLowerCase
    n.map(c => if (c >= 'ァ' && c <= 'ヶ') (c - 0x60).toChar else c)
  }

  /** 絵文字の名前（日本語. なければ英語）. 表にない絵文字は空. */
  def name(emoji: String): String =
    byEmoji.get(emoji).orElse(byEmoji.get(emoji.replace("️", ""))).map(e =>
      if (e.ja.nonEmpty) e.ja else e.en
    ).getOrElse("")

  /**
   * q に当たる絵文字（よく当たるものから）. 名前と同じ・名前で始まる・名前に含む、の順.
   * 同じ当たり方なら preferred（画面の分類に並んでいる絵文字）の順を先にする.
   */
  def search(q: String, preferred: Seq[String] = Nil, limit: Int = 120): List[String] = {
    val terms = normalize(q).split("\\s+").filter(_.nonEmpty).toList
    if (terms.isEmpty) Nil
    else {
      val rank = preferred.distinct.zipWithIndex.toMap
      def score(e: Entry): Option[Int] = {
        val ss = terms.map { t =>
          e.keys.iterator.map(k =>
            if (k == t) 0 else if (k.startsWith(t)) 1 else if (k.contains(t)) 2 else 9
          ).minOption.getOrElse(9)
        }
        Option.when(ss.forall(_ < 9))(ss.sum)
      }
      entries.zipWithIndex.flatMap((e, i) => score(e).map(s => (s, rank.getOrElse(e.emoji, Int.MaxValue), i, e.emoji)))
        .sortBy(x => (x._1, x._2, x._3)).take(limit).map(_._4).toList
    }
  }
}

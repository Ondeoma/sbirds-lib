package sbirds.http

import cats.effect.*
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import sbirds.auth.SecretBox
import sbirds.db.JobLock
import sbirds.observe.Log
import sbirds.shared.LibErrorCode

import java.nio.charset.StandardCharsets.UTF_8
import java.util.Base64
import scala.concurrent.duration.*

/**
 * DB に持つ秘密の値を、今の鍵の v2 にそろえる. 起動のときに裏で 1 回動かす（JobLock で 1 台だけ）. 何度動かしても同じ結果になる.
 *  - `Plain`: 前の版の平文の列を、暗号文の列（と、値で引くためのハッシュの列）に移し、平文の列を null にする.
 *  - `Column`: 前の形式（v1・接頭辞なし）と前の鍵（`APP_SECRET_PREVIOUS`）の暗号文を、今の鍵の v2 に書き直す.
 * 開けなかった値はそのまま残し、SBL-9601 でログに出す（値は出さない）. 読んだあとに書き換えられた行は触らない（次の回に回す）.
 *
 * 列の中身がそのまま値の列だけを扱う. JSON の中に暗号文がある列などは、サービスの側で書き直す（`SecretBox.rewrite`）.
 * 表・列の名前は Fragment.const で SQL に埋めるので、コードに書いた定数だけを渡す（識別子の形でなければ作るときに失敗する）.
 */
object SecretRewrap {

  /** 1 回に読む行の数. */
  val BatchSize: Int = 500

  /** 表・列の名前の形. */
  private val Ident = "[a-z_][a-z0-9_]*".r

  private def names(ns: List[String]): Unit =
    ns.foreach(n => require(Ident.matches(n), s"表・列の名前の形ではありません: $n"))

  /** 行の鍵の SQL（text. 複数の列は ":" でつなぐ）. */
  private def keySql(keys: List[String]): Fragment =
    Fragment.const(keys.map(k => s"$k::text").mkString("concat_ws(':', ", ", ", ")"))

  /**
   * 書き直す暗号文の列.
   * @param table   表
   * @param column  暗号文の列（text. bytes なら bytea）
   * @param keys    行の鍵の列（文脈に入れる. 複数なら値を ":" でつなぐ. 既定は id）
   * @param context 行の鍵（text にした値）から文脈を作る（既定は `SecretBox.context(table, column, 行の鍵)`）
   * @param bytes   bytea の列（v2 は文字列を UTF-8 で入れる. それ以外は、前の形〔iv + 暗号文の生のバイト列〕として読む）
   */
  final case class Column(table: String,
                          column: String,
                          keys: List[String] = List("id"),
                          context: Option[String => String] = None,
                          bytes: Boolean = false) {
    require(keys.nonEmpty, "行の鍵の列がありません")
    names(table :: column :: keys)

    def contextOf(rowKey: String): String = context.fold(SecretBox.context(table, column, rowKey))(_(rowKey))
  }

  /** lib の LinkClient が持つ、兄弟のサービスのトークン（integration_token.token_enc. 行の鍵は利用者と相手）. */
  val IntegrationToken: Column = Column("integration_token", "token_enc", List("user_id", "provider"))

  /**
   * 暗号文の列に移す平文の列（前の版の列. 移したら null にする）. 文脈は `SecretBox.context(table, enc, 行の鍵)`.
   * @param table 表
   * @param plain 平文の列（text）
   * @param enc   暗号文の列（text）
   * @param keys  行の鍵の列（既定は id）
   * @param hash  値で引くためのハッシュの列（`SecretBox.hash`. 公開リンクの値など. 無ければ None）
   * @param where 移す行の条件（`kind = 'stui'` など. コードに書いた定数だけを渡す）
   */
  final case class Plain(table: String,
                         plain: String,
                         enc: String,
                         keys: List[String] = List("id"),
                         hash: Option[String] = None,
                         where: Option[String] = None) {
    require(keys.nonEmpty, "行の鍵の列がありません")
    names(table :: plain :: enc :: keys ++ hash)

    def contextOf(rowKey: String): String = SecretBox.context(table, enc, rowKey)

    /** 書き直す暗号文の列（移したあとの列. Column の一覧に入れる）. */
    def column: Column = Column(table, enc, keys)
  }

  /** 1 回分の結果. */
  final case class Result(done: Int, failed: Int) {
    def +(o: Result): Result = Result(done + o.done, failed + o.failed)
  }

  private def sum(rs: List[Result]): Result = rs.foldLeft(Result(0, 0))(_ + _)

  /**
   * 平文の列を移してから、暗号文の列を書き直す（JobLock を取れたノードだけ. 取れなければ何もしない）.
   * plains の暗号文の列は、columns に入れなくても書き直す.
   */
  def run(xa: Transactor[IO], lock: JobLock, box: SecretBox)(columns: List[Column],
                                                             plains: List[Plain] = Nil): IO[Unit] =
    lock.exclusive("secret-rewrap", 30.minutes) {
      for {
        p <- plains.traverse(plain(xa, box, _)).map(sum)
        all = (columns ++ plains.map(_.column)).distinctBy(c => (c.table, c.column))
        r <- all.traverse(column(xa, box, _)).map(sum)
        _ <- Log.println(s"[secret-rewrap] 平文の暗号化 ${p.done} 件・書き直し ${r.done} 件・開けなかった ${r.failed} 件")
          .whenA(p.done > 0 || r.done > 0 || r.failed > 0)
      } yield ()
    }.handleErrorWith(e => Log.report(LibErrorCode.SecretRewrapFailed, e.toString, e))

  /** keyset で BatchSize 件ずつ読んで処理する. */
  private def batches[A](read: String => IO[List[(String, A)]])(one: (String, A) => IO[Result]): IO[Result] = {
    def loop(after: String, acc: Result): IO[Result] =
      read(after).flatMap { rows =>
        rows.traverse(one.tupled).map(rs => acc + sum(rs)).flatMap { r =>
          if rows.size < BatchSize then IO.pure(r) else loop(rows.last._1, r)
        }
      }
    loop("", Result(0, 0))
  }

  /** 1 つの平文の列を移す. done は移した行の数. */
  def plain(xa: Transactor[IO], box: SecretBox, p: Plain): IO[Result] = {
    val t = Fragment.const(p.table)
    val col = Fragment.const(p.plain)
    val id = keySql(p.keys)
    val cond = p.where.fold(Fragment.empty)(w => fr"and (" ++ Fragment.const(w) ++ fr")")
    batches[String](after =>
      (fr"select" ++ id ++ fr"," ++ col ++ fr"from" ++ t ++ fr"where" ++ col ++ fr"is not null" ++ cond ++ fr"and" ++
        id ++ fr"> $after order by" ++ id ++ fr"limit $BatchSize").query[(String, String)].to[List].transact(xa)
    ) { (key, value) =>
      val h = p.hash.fold(Fragment.empty)(c => fr"," ++ Fragment.const(c) ++ fr"= ${SecretBox.hash(value)}")
      (fr"update" ++ t ++ fr"set" ++ Fragment.const(p.enc) ++ fr"= ${box.encrypt(value, p.contextOf(key))}" ++ h ++
        fr"," ++ col ++ fr"= null where" ++ id ++ fr"= $key and" ++ col ++ fr"= $value")
        .update.run.transact(xa).map(n => Result(n, 0))
    }
  }

  /** 1 つの暗号文の列を書き直す. done は書き直した行の数. */
  def column(xa: Transactor[IO], box: SecretBox, c: Column): IO[Result] = {
    val t = Fragment.const(c.table)
    val col = Fragment.const(c.column)
    val id = keySql(c.keys)
    val prefix = box.currentPrefix

    def fail(key: String) = Log.report(LibErrorCode.SecretUnreadable, s"${c.table}.${c.column}:$key").as(Result(0, 1))

    if !c.bytes then
      batches[String](after =>
        (fr"select" ++ id ++ fr"," ++ col ++ fr"from" ++ t ++ fr"where" ++ col ++ fr"<> '' and" ++ col ++
          fr"not like ${prefix + "%"} and" ++ id ++ fr"> $after order by" ++ id ++ fr"limit $BatchSize")
          .query[(String, String)].to[List].transact(xa)
      ) { (key, enc) =>
        box.rewrite(enc, c.contextOf(key)).fold(fail(key))(v =>
          (fr"update" ++ t ++ fr"set" ++ col ++ fr"= $v where" ++ id ++ fr"= $key and" ++ col ++ fr"= $enc")
            .update.run.transact(xa).map(n => Result(n, 0))
        )
      }
    else {
      // bytea: 値は base64 で読み比べる（PostgreSQL の encode は 76 文字ごとに改行を入れるので外す）
      val b64 = fr"replace(encode(" ++ col ++ fr", 'base64'), E'\\n', '')"
      batches[String](after =>
        (fr"select" ++ id ++ fr"," ++ b64 ++ fr"from" ++ t ++ fr"where length(" ++ col ++ fr") > 0 and" ++
          fr"substring(" ++ col ++ fr"from 1 for ${prefix.length}) <> convert_to($prefix, 'UTF8') and" ++
          id ++ fr"> $after order by" ++ id ++ fr"limit $BatchSize").query[(String, String)].to[List].transact(xa)
      ) { (key, enc) =>
        val raw = Base64.getDecoder.decode(enc)
        // v2 の文字列として、だめなら前の形として（前の形の iv がたまたま "v2:" で始まることもある）
        val asText = Option.when(raw.startsWith("v2:".getBytes(UTF_8)))(new String(raw, UTF_8))
        (asText.toList :+ ("v1:" + enc)).iterator.flatMap(box.rewrite(_, c.contextOf(key))).nextOption()
          .fold(fail(key))(v =>
            (fr"update" ++ t ++ fr"set" ++ col ++ fr"= convert_to($v, 'UTF8') where" ++ id ++ fr"= $key and" ++ col ++
              fr"= decode($enc, 'base64')").update.run.transact(xa).map(n => Result(n, 0))
          )
      }
    }
  }
}

package sbirds.db

import cats.effect.*
import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*

import java.time.Instant
import java.util.UUID

/**
 * 画面のセッションの表と、ログインの途中の状態（OIDC の state・PKCE の verifier・nonce・戻り先）の表の SQL.
 * 表と列の名前だけをサービスごとに変える（`IdpRevokeSql` と同じやり方. 名前は Fragment.const でそのまま SQL に埋めるので、
 * コードに書いた定数だけを渡す. 識別子の形でなければ作るときに失敗する）.
 *
 * セッションの表は、トークンのハッシュ（bytea）・利用者の ID・期限・ログインしたときの項目（`LoginResult.sessionClaims`）を持つ.
 *
 * @param sessions     セッションの表
 * @param hash         トークンのハッシュの列
 * @param user         利用者の ID の列
 * @param expires      期限の列
 * @param claims       ログインしたときの項目の列
 * @param loginStates  ログインの途中の状態の表（state・verifier・nonce・return_to・created_at）
 * @param stateMinutes ログインの途中の状態を使える分数
 * @param keepMinutes  ログインの途中の状態を purge で消すまでの分数
 */
final case class SessionSql(sessions: String = "session",
                            hash: String = "token_hash",
                            user: String = "user_id",
                            expires: String = "expires_at",
                            claims: String = "sso_claims",
                            loginStates: String = "login_state",
                            stateMinutes: Int = 15,
                            keepMinutes: Int = 60) {

  List(sessions, hash, user, expires, claims, loginStates).foreach(SessionSql.ident)
  require(stateMinutes > 0 && keepMinutes > 0, "分数は正の数にしてください")

  private def c(n: String): Fragment = Fragment.const(n)
  private def minutes(n: Int): Fragment = Fragment.const(s"interval '$n minutes'")

  /**
   * セッションを作る. extra は、ほかに入れる列と値（例: `"ip" -> fr0"$ip"`. 列の名前はコードに書いた定数だけ）.
   */
  def create(tokenHash: Array[Byte],
             userId: UUID,
             expiresAt: Instant,
             loginClaims: Option[String],
             extra: List[(String, Fragment)] = Nil): ConnectionIO[Unit] = {
    extra.foreach((n, _) => SessionSql.ident(n))
    val names = List(hash, user, expires, claims) ++ extra.map(_._1)
    val values = List(fr0"$tokenHash", fr0"$userId", fr0"$expiresAt", fr0"$loginClaims") ++ extra.map(_._2)
    (fr"insert into" ++ c(sessions) ++ c(names.mkString("(", ", ", ")")) ++ fr"values (" ++
      values.intercalate(fr0", ") ++ fr0")").update.run.void
  }

  /** 期限内のセッションの利用者の ID（利用者が使えるかは見ない. 呼ぶ側で確かめる）. */
  def userId(tokenHash: Array[Byte], now: Instant): ConnectionIO[Option[UUID]] =
    (fr"select" ++ c(user) ++ fr"from" ++ c(sessions) ++ fr"where" ++ c(hash) ++ fr"= $tokenHash and" ++ c(expires) ++
      fr"> $now").query[UUID].option

  /**
   * 期限内のセッションの持ち主を 1 回の問い合わせで読む. セッションの表は `s`、利用者の表は alias で引ける.
   * select は読む列（`s.auth_time` などセッションの列も可）、usable は利用者を使えるかの条件（例: `fr"not u.disabled"`）.
   */
  def owner[A: Read](tokenHash: Array[Byte],
                     now: Instant,
                     select: Fragment,
                     usable: Option[Fragment],
                     users: String = "app_user",
                     alias: String = "u"): ConnectionIO[Option[A]] = {
    SessionSql.ident(users)
    SessionSql.ident(alias)
    val as = if alias == users then Fragment.empty else c(alias)
    (fr"select" ++ select ++ fr"from" ++ c(sessions) ++ fr"s join" ++ c(users) ++ as ++ fr"on" ++ c(s"$alias.id") ++
      fr"=" ++ c(s"s.$user") ++ fr"where" ++ c(s"s.$hash") ++ fr"= $tokenHash and" ++ c(s"s.$expires") ++ fr"> $now" ++
      usable.fold(Fragment.empty)(u => fr"and" ++ u)).query[A].option
  }

  /** ログインしたときの項目（OIDC でログインしたとき. `AppNames.fromStored` で読む）. */
  def claimsOf(tokenHash: Array[Byte]): ConnectionIO[Option[String]] = claimsQuery(tokenHash).option.map(_.flatten)

  /**
   * その人の最後のログインの項目（期限がいちばん先のセッション）. その人のセッションが無ければ、ほかの人の最後のログインの項目.
   * メールなど、画面の外でアプリの表示名（`AppNames.fromStored` の `SelfKey`）を出すときに使う.
   */
  def latestClaims(userId: UUID): ConnectionIO[Option[String]] =
    (fr"select" ++ c(claims) ++ fr"from" ++ c(sessions) ++ fr"where" ++ c(claims) ++ fr"is not null order by" ++
      c(user) ++ fr"= $userId desc," ++ c(expires) ++ fr"desc limit 1").query[String].option

  private[db] def claimsQuery(tokenHash: Array[Byte]): Query0[Option[String]] =
    (fr"select" ++ c(claims) ++ fr"from" ++ c(sessions) ++ fr"where" ++ c(hash) ++ fr"= $tokenHash").query[Option[
      String
    ]]

  /** セッションを消す（消した数）. */
  def delete(tokenHash: Array[Byte]): ConnectionIO[Int] =
    (fr"delete from" ++ c(sessions) ++ fr"where" ++ c(hash) ++ fr"= $tokenHash").update.run

  /** その人のセッションを全部消す（消した数）. */
  def deleteUser(userId: UUID): ConnectionIO[Int] =
    (fr"delete from" ++ c(sessions) ++ fr"where" ++ c(user) ++ fr"= $userId").update.run

  /** 期限の切れたセッションと、keepMinutes を過ぎたログインの途中の状態を消す. */
  def purge(now: Instant): ConnectionIO[Unit] =
    (fr"delete from" ++ c(sessions) ++ fr"where" ++ c(expires) ++ fr"< $now").update.run *>
      (fr"delete from" ++ c(loginStates) ++ fr"where created_at < now() -" ++ minutes(keepMinutes)).update.run.void

  /** ログインの途中の状態を残す. */
  def saveState(state: String, verifier: String, nonce: String, returnTo: String): ConnectionIO[Unit] =
    (fr"insert into" ++ c(loginStates) ++
      fr"(state, verifier, nonce, return_to) values ($state, $verifier, $nonce, $returnTo)").update.run.void

  /** ログインの途中の状態を取り出して消す（1 回だけ・stateMinutes 以内）. (verifier, nonce, return_to) を返す. */
  def takeState(state: String): ConnectionIO[Option[(String, String, String)]] =
    (fr"delete from" ++ c(loginStates) ++ fr"where state = $state and created_at > now() -" ++ minutes(stateMinutes) ++
      fr"returning verifier, nonce, return_to").query[(String, String, String)].option
}

object SessionSql {
  private val Ident = "[A-Za-z_][A-Za-z0-9_]*".r

  private[db] def ident(n: String): Unit = require(Ident.matches(n), s"表・列の名前の形ではありません: $n")
}

/**
 * セッションとログインの途中の状態を持つストア（各サービスの UserStore が継ぐ）. 同じ形のメソッドをここに置く.
 * 作る・持ち主を読む・期限切れを消すは、サービスごとに引数や消すものが違うので、`sessions` を使ってサービスで書く.
 */
abstract class SessionTxStore(xa: Transactor[IO], protected val sessions: SessionSql = SessionSql())
  extends TxStore(xa) {

  /** セッションに持った項目（OIDC でログインしたとき. AppNames.fromStored で読む）. */
  def sessionClaims(hash: Array[Byte]): IO[Option[String]] = tx(sessions.claimsOf(hash))

  /** その人（いなければ、ほかの人）の最後のログインの項目（メールなどで、アプリの表示名を出すとき. SessionSql.latestClaims）. */
  def latestSessionClaims(userId: UUID): IO[Option[String]] = tx(sessions.latestClaims(userId))

  /** セッションを消す. */
  def deleteSession(hash: Array[Byte]): IO[Unit] = tx(sessions.delete(hash)).void

  def saveLoginState(state: String, verifier: String, nonce: String, returnTo: String): IO[Unit] =
    tx(sessions.saveState(state, verifier, nonce, returnTo))

  /** 取り出して消す（1回だけ・stateMinutes 以内）. */
  def takeLoginState(state: String): IO[Option[(String, String, String)]] = tx(sessions.takeState(state))
}

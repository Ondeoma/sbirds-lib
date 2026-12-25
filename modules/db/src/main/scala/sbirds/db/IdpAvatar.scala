package sbirds.db

import cats.syntax.all.*
import doobie.*
import doobie.implicits.*
import doobie.postgres.implicits.*

import java.time.Instant
import java.util.UUID

/**
 * アイコンの sruru との連携（sruru のアプリの設定 avatarSync）の今の値. `sbirds.http.AvatarSync` が定期的に読み直して入れる.
 * 連携しているあいだは、サービスに保存したアイコンを使わず、IdP のアイコン（OIDC の picture）を出す.
 * 表示の URL を SQL で組むサービスは、`useLocal` を条件に足す（例: `case when ${IdpAvatar.useLocal} and avatar_version is not null then … else avatar_url end`）.
 */
object IdpAvatar {

  @volatile private var on: Boolean = false

  /** 連携しているか. */
  def synced: Boolean = on

  /** 値を入れる（`AvatarSync` が使う. テストでは、終わったら必ず false に戻す）. */
  def set(v: Boolean): Unit = on = v

  /** SQL の条件: サービスに保存したアイコンを使うか（連携していないときだけ true）. 呼ぶたびに今の値で組む. */
  def useLocal: Fragment = if on then fr0"false" else fr0"true"

  /**
   * IdP のアイコンの URL に版（?v=）を付け直す. sruru の picture は決まった URL（数分ブラウザに控えられる）なので、
   * サービスから上げ直した直後に、ほかの人の画面でもすぐ新しい画像になるよう、保存する URL に付ける.
   */
  def bust(url: String, at: Instant): String = {
    val (path, query) = url.span(_ != '?')
    val rest = query.drop(1).split('&').filter(p => p.nonEmpty && !p.startsWith("v=")).toList
    path + "?" + (rest :+ s"v=${at.getEpochSecond}").mkString("&")
  }

  // ---------------------------------------------------------------- app_user の SQL（各サービスで同じ形）

  /**
   * 連携中に上げ直した・外したとき: app_user.avatar_url（IdP の picture）に版を付け直す. 付けた URL を返す（avatar_url が無ければ None）.
   * avatar_url が常に IdP の値のサービス（保存したアイコンの URL は表示のときに組む）が使う.
   */
  def bustUrl(userId: UUID, at: Instant): ConnectionIO[Option[String]] =
    sql"select avatar_url from app_user where id = $userId".query[Option[String]].option.map(_.flatten).flatMap(
      _.traverse { u =>
        val v = bust(u, at)
        sql"update app_user set avatar_url = $v where id = $userId".update.run.as(v)
      }
    )

  /**
   * 保存したアイコンの URL を avatar_url に書き込むサービス（app_user に avatar_key・idp_avatar_url を持つ）が使う SQL.
   * IdP の picture はいつも idp_avatar_url に持ち、連携中は avatar_url も IdP の値にする.
   */
  object Copied {

    /**
     * IdP の picture を入れる set の項目（`update app_user set …`・`on conflict (sub) do update set …`）. picture は値か列（excluded.idp_avatar_url など）の SQL.
     * 保存したアイコンがある人は、連携していないあいだと、picture が無いときは、保存したアイコンのままにする（頭文字に戻さない）.
     */
    def setPicture(picture: Fragment): Fragment =
      fr"""idp_avatar_url = $picture, avatar_url = case
             when app_user.avatar_key is not null and (${IdpAvatar.useLocal} or $picture is null) then app_user.avatar_url
             else $picture end"""

    /**
     * 連携中に上げ直した・外したとき: idp_avatar_url と avatar_url を、版を付け直した IdP の URL にする. idp_avatar_url が無ければ何もしない
     * （sruru が変更を知らせてくるので、サービスの `UserEventHandler.updated` が picture を入れる）.
     */
    def bust(userId: UUID, at: Instant): ConnectionIO[Option[String]] =
      sql"select idp_avatar_url from app_user where id = $userId".query[Option[String]].option.map(_.flatten).flatMap(
        _.traverse { u =>
          val v = IdpAvatar.bust(u, at)
          sql"update app_user set idp_avatar_url = $v, avatar_url = $v where id = $userId".update.run.as(v)
        }
      )

    /**
     * 連携の切り替え（`AvatarSync.poll` の onChange）: 自分のアイコンを保存している人の avatar_url を書き換える.
     * ON: IdP のアイコンにする（idp_avatar_url がまだ無い人は保存したアイコンのまま. 次のログインか、変更の知らせで IdP のアイコンになる）.
     * OFF: 保存したアイコン（`/api/users/{id}/avatar?v=`. 版はキーから作る）に戻す.
     * どちらも何度動かしても同じ結果になる（複数のノードで同時に動いてよい）.
     */
    def apply(on: Boolean): ConnectionIO[Int] =
      if on then
        sql"""update app_user set avatar_url = idp_avatar_url
              where avatar_key is not null and idp_avatar_url is not null
                and avatar_url is distinct from idp_avatar_url""".update.run
      else
        sql"""update app_user set avatar_url = '/api/users/' || id || '/avatar?v=' || left(md5(avatar_key), 8)
              where avatar_key is not null and (avatar_url is null or avatar_url not like '/api/users/%')""".update.run
  }
}

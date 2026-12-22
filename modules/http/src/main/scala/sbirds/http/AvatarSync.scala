package sbirds.http

import cats.effect.*
import sbirds.auth.IdpDirectory
import sbirds.db.{IdpAvatar, Periodic}
import sbirds.observe.Log
import sbirds.shared.LibErrorCode

import scala.concurrent.duration.*

/**
 * アイコンの sruru との連携. sruru のアプリの設定（avatarSync）を定期的に読み、`IdpAvatar` に入れる.
 * 連携しているあいだ、サービスは利用者の上げたアイコンを `upload` で sruru に送り（自分では保存しない）、
 * 表示は保存したアイコンの代わりに IdP のアイコン（OIDC の picture）にする. 保存してあるアイコンは消さない（連携をやめれば元に戻る）.
 */
final class AvatarSync(directory: IdpDirectory) {

  @volatile private var known: Option[Boolean] = None

  /** 連携しているか. */
  def enabled: Boolean = IdpAvatar.synced

  /**
   * 設定を読み直す. 起動して最初に読めたときと、値が変わったときに onChange を呼ぶ
   * （連携の有無で表示の URL を書き換えるサービスが、止まっていたあいだの切り替えにも追いつけるように）.
   */
  def refresh(onChange: Boolean => IO[Unit] = _ => IO.unit): IO[Unit] =
    directory.avatarSync.flatMap {
      case None => Log.report(LibErrorCode.AvatarSyncReadFailed, "directory/settings")
      case Some(v) if known.contains(v) => IO.unit
      case Some(v) =>
        IO { IdpAvatar.set(v); known = Some(v) } *>
          Log.println(s"[avatar-sync] アイコンの sruru との連携: ${if v then "有効" else "無効"}") *> onChange(v)
    }

  /** every ごとに読み直す（キャンセルされるまで終わらない）. */
  def poll(every: FiniteDuration = 1.minute)(onChange: Boolean => IO[Unit] = _ => IO.unit): IO[Nothing] =
    Periodic.run(Duration.Zero, every, LibErrorCode.AvatarSyncReadFailed)(refresh(onChange))

  /** 利用者の上げたアイコンを sruru のアイコンにする. 失敗は Left（画面に出す文言）. */
  def upload(sub: String, image: Array[Byte], contentType: String): IO[Either[String, Unit]] =
    directory.putAvatar(sub, image, contentType)

  /** 利用者の sruru のアイコンを外す. */
  def remove(sub: String): IO[Either[String, Unit]] = directory.deleteAvatar(sub)
}

object AvatarSync {

  /** 何もしない（OIDC を使わないときや、テスト）. 連携は無効のまま. */
  def none: AvatarSync = new AvatarSync(IdpDirectory.none)
}

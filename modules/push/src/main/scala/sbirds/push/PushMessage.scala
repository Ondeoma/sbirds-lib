package sbirds.push

/**
 * 通知の中身（Service Worker の push で表示する）. url は開くページ（同じサイトのパス）、tag は同じものをまとめる印.
 * badge はアプリのアイコンに出す未読の数（画面の Badge と同じ数え方で渡す. 0 なら印を消す. None なら数のない印）.
 */
final case class PushMessage(title: String,
                             body: String,
                             url: String,
                             tag: Option[String] = None,
                             badge: Option[Int] = None)

/** 通知をクリックしたときの開き方（個人設定. 表 push_pref）. 既定は新しいタブ. */
object PushOpen {

  /** 常に新しいタブ（ウィンドウ）で開く. */
  val NewTab = "new"

  /** 開いている画面があれば、その中で切り替える（無ければ新しく開く）. */
  val Focus = "focus"

  val all: Set[String] = Set(NewTab, Focus)
  val Default: String = NewTab
}

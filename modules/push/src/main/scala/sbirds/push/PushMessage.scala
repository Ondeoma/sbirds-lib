package sbirds.push

/** 通知の中身（Service Worker の push で表示する）. url は開くページ（同じサイトのパス）、tag は同じものをまとめる印. */
final case class PushMessage(title: String, body: String, url: String, tag: Option[String] = None)

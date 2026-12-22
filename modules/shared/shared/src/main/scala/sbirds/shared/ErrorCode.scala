package sbirds.shared

/**
 * エラーコード. 各サービスは ErrorCode.scala の1ファイルに enum でまとめて定義する.
 * {{{
 * enum ErrorCode(val code: String, val status: Int, val message: String) extends sbirds.shared.ErrorCode {
 *   case TaskNotFound extends ErrorCode("SKEA-2001", 404, "タスクが見つかりません")
 * }
 * }}}
 * code は「サービス名の大文字-4桁の数字」. 1桁目で分類する（1: 認証・共通, 2〜8: 機能ごと, 9: サーバー内部・バックグラウンドの処理）.
 * status は HTTP の応答のステータス（ログだけに出るものは 500）.
 */
trait ErrorCode {

  /** 例: SKEA-2001 */
  def code: String

  def status: Int

  /** 既定の文言（利用者に見せる） */
  def message: String
}

/** sbirds-lib の中で使うエラーコード（SBL-xxxx）. */
enum LibErrorCode(val code: String, val status: Int, val message: String) extends ErrorCode {
  case BadBody extends LibErrorCode("SBL-1001", 400, "リクエストの内容が正しくありません")
  case NotLoggedIn extends LibErrorCode("SBL-1002", 401, "ログインしてください")
  case CrossSite extends LibErrorCode("SBL-1003", 403, "別のサイトからの要求は受け付けません")
  case TooManyRequests extends LibErrorCode("SBL-1004", 429, "しばらく待ってから、もう一度お試しください")
  case TooLarge extends LibErrorCode("SBL-1005", 413, "送られたデータが大きすぎます")
  case FileInfected extends LibErrorCode("SBL-1101", 422, "ウイルスが見つかったため、ファイルを保存できませんでした")
  case UserEventBadRequest extends LibErrorCode("SBL-1006", 400, "利用者の変更の知らせの本文が正しくありません")
  case UserEventUnverified extends LibErrorCode("SBL-1007", 401, "利用者の変更の知らせを確かめられませんでした")
  case Unexpected extends LibErrorCode("SBL-9001", 500, "サーバーでエラーが起きました")
  case BusHandlerFailed extends LibErrorCode("SBL-9101", 500, "ノード間の通知の処理に失敗しました")
  case BusListenerDisconnected extends LibErrorCode("SBL-9102", 503, "ノード間の通知の接続が切れました（つなぎ直します）")
  case ClusterHeartbeatFailed extends LibErrorCode("SBL-9103", 500, "ノードのハートビートに失敗しました")
  case ClusterLeaveFailed extends LibErrorCode("SBL-9104", 500, "ノードの登録を消せませんでした")
  case ClusterRefreshFailed extends LibErrorCode("SBL-9105", 500, "生きているノードの一覧を読めませんでした")
  case DatabaseNotReady extends LibErrorCode("SBL-9201", 503, "データベースに接続できません（つながるまで再試行します）")
  case MigrateNotPrimary
    extends LibErrorCode("SBL-9202", 503, "マイグレーションの接続先がプライマリではありません（DB の切り替わりの最中かもしれません）")
  case MigrationLost extends LibErrorCode("SBL-9203", 503, "適用したはずのマイグレーションが履歴にありません（DB の切り替わりで失われた可能性があります）")
  case MigrationConflict
    extends LibErrorCode("SBL-9204", 500, "マイグレーションが DB の今の状態と合いません（列・表がすでにあるなど）。履歴の表と実際の表を確かめてください")
  case PushFailed extends LibErrorCode("SBL-9301", 500, "プッシュ通知を送れませんでした")
  case PushRejected extends LibErrorCode("SBL-9302", 502, "プッシュのサービスが通知を受け付けませんでした")
  case ScanUnavailable
    extends LibErrorCode("SBL-9501", 503, "ウイルスチェックを行えないため、ファイルを保存できませんでした。しばらくしてからお試しください")
  case ScanSkippedOnFailure extends LibErrorCode("SBL-9502", 500, "ウイルスチェックを行えなかったため、チェックせずに保存しました")
  case UserEventFailed extends LibErrorCode("SBL-9401", 500, "利用者の変更の知らせを処理できませんでした")
  case IdpStatusFailed
    extends LibErrorCode("SBL-9402", 502, "IdP に利用者の状態を問い合わせられませんでした（この回の照らし合わせは飛ばします）")
  case UserReconcileFailed extends LibErrorCode("SBL-9403", 500, "IdP との利用者の照らし合わせに失敗しました")
  case AvatarSyncReadFailed extends LibErrorCode("SBL-9404", 502, "IdP からアイコンの連携の設定を読めませんでした（前の設定のままにします）")
  case AvatarSyncUploadFailed extends LibErrorCode("SBL-9405", 502, "IdP（sruru）にアイコンを登録できませんでした。しばらくしてからお試しください")
  case SecretUnreadable extends LibErrorCode(
      "SBL-9601",
      500,
      "保存した秘密の値を開けませんでした（APP_SECRET を変えたなら、前の値を APP_SECRET_PREVIOUS に入れてください）"
    )
  case SecretRewrapFailed extends LibErrorCode("SBL-9602", 500, "保存した秘密の値を、今の鍵に書き直せませんでした")
  case LinkAccountMismatch
    extends LibErrorCode("SBL-1008", 409, "連携を始めた利用者と、連携先で許可した利用者が違うため、トークンを失効させて保存しませんでした")
  case LinkStoredMismatch
    extends LibErrorCode("SBL-1009", 409, "保存していた連携のトークンが、連携先では別の利用者のものだったため、失効させて消しました")
  case LinkCheckFailed extends LibErrorCode("SBL-9701", 500, "保存した連携のトークンの持ち主を確かめられませんでした")
  case ServerTlsInvalid
    extends LibErrorCode("SBL-9801", 500, "TLS の待ち受けの設定（HTTP_TLS_CERT_FILE・HTTP_TLS_KEY_FILE など）が正しくないため、起動できません")
}

/**
 * 発生したエラー（コードと、その場の文言）. 処理の結果（Either の Left）や例外として運ぶ.
 * detail を省くとコードの既定の文言になる.
 */
final case class AppError(code: ErrorCode, detail: Option[String] = None, cause: Option[Throwable] = None)
  extends Exception(detail.getOrElse(code.message), cause.orNull) {
  def message: String = detail.getOrElse(code.message)
  def status: Int = code.status
}

object AppError {
  def apply(code: ErrorCode, detail: String): AppError = AppError(code, Some(detail))
}

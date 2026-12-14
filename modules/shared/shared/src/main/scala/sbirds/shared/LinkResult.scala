package sbirds.shared

/** 兄弟のサービスとの連携（sbirds.links.LinkRoutes）の戻りに付く result の値と、画面に出す文言（サーバーと画面で共通）. */
object LinkResult {

  /** 相手で許可した利用者が、連携を始めた利用者と違った（トークンは失効させ、保存していない）. */
  val AccountMismatch = "account_mismatch"

  /** result=account_mismatch のときの文言（name は連携先の表示名）. */
  def accountMismatchMessage(name: String): String =
    s"$name では、連携を始めたのとは別のアカウントで許可されたため、連携しませんでした。$name に同じアカウントでログインし直してから、もう一度連携してください"
}

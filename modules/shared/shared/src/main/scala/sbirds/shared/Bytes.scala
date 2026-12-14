package sbirds.shared

/** バイト数の表示（1.2 KB など. 画面とサーバーで同じ表記にする）. */
object Bytes {
  def format(n: Long): String =
    if (n < 1024) s"$n B"
    else if (n < 1024L * 1024) f"${n / 1024.0}%.1f KB"
    else if (n < 1024L * 1024 * 1024) f"${n / 1024.0 / 1024.0}%.1f MB"
    else f"${n / 1024.0 / 1024.0 / 1024.0}%.2f GB"
}

package sbirds.shared

import scala.scalajs.js

/** Unicode の NFKC 正規化（ブラウザの String.prototype.normalize）. */
private[shared] object Nfkc {
  def apply(s: String): String = s.asInstanceOf[js.Dynamic].normalize("NFKC").asInstanceOf[String]
}

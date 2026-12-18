package sbirds.shared

import java.text.Normalizer

/** Unicode の NFKC 正規化. */
private[shared] object Nfkc {
  def apply(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC)
}

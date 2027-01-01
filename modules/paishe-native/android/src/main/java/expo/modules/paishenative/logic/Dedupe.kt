package expo.modules.paishenative.logic

import java.security.MessageDigest

object Dedupe {
  /** Fingerprint of an alert's words, to recognise the very same one again. Matching rules: ledger.Ledger. */
  fun messageHash(source: String, sender: String?, text: String): String {
    val norm = TxParser.normalize(text).lowercase()
    val bytes = MessageDigest.getInstance("SHA-256").digest("$source|${sender ?: ""}|$norm".toByteArray())
    return bytes.joinToString("") { "%02x".format(it) }
  }
}

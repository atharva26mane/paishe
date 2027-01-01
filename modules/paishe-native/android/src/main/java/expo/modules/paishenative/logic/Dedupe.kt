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

/** Comparing ref numbers. They are stored and shown as they were written. */
object Refs {
  /** Bank refs are read up to 16 digits long. */
  private const val PAD_TO = 16

  /**
   * What two refs are compared by. Some apps drop the zeros a number starts with, so those don't count;
   * every other digit does. Refs with letters in them are compared whole.
   */
  fun key(ref: String?): String? {
    val r = ref?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return null
    return if (r.all { it in '0'..'9' }) r.trimStart('0').ifEmpty { r } else r
  }

  /** Every way [ref] can be stored, so a lookup can use the index on the column. */
  fun spellings(ref: String): List<String> {
    val r = ref.trim().uppercase()
    val k = key(r) ?: return emptyList()
    if (k.startsWith("0") || !k.all { it in '0'..'9' }) return listOf(r)
    return (k.length..maxOf(PAD_TO, r.length)).map { k.padStart(it, '0') }
  }
}

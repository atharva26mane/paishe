package expo.modules.paishenative.logic

import java.security.MessageDigest

/** A transaction already saved, as far as duplicate checks need it. */
data class ExistingTx(
  val id: Long,
  val type: TxType,
  val amountPaise: Long,
  val time: Long,
  val upiRef: String?,
  val source: String,
)

object Dedupe {
  const val WINDOW_MS = 3 * 60 * 1000L

  /**
   * Same payment reported twice (bank SMS + UPI app notification, or the same ref twice).
   *  - same UPI ref and same type -> duplicate
   *  - same type + same amount within 3 minutes -> duplicate, but only when the two came from
   *    different sources (SMS vs notification) and they don't carry two different refs.
   *    Two SMS for the same amount a minute apart are two real payments (e.g. two teas).
   */
  fun findDuplicate(new: ParsedTx, existing: List<ExistingTx>): Long? {
    val ref = new.upiRef
    if (ref != null) {
      existing.firstOrNull { it.upiRef == ref && it.type == new.type }?.let { return it.id }
    }
    return existing.firstOrNull { e ->
      e.type == new.type &&
        e.amountPaise == new.amountPaise &&
        kotlin.math.abs(e.time - new.time) <= WINDOW_MS &&
        e.source != new.source &&
        !(e.upiRef != null && ref != null && e.upiRef != ref)
    }?.id
  }

  /** Hash used to ignore an identical message seen twice. */
  fun messageHash(source: String, sender: String?, text: String): String {
    val norm = TxParser.normalize(text).lowercase()
    val bytes = MessageDigest.getInstance("SHA-256").digest("$source|${sender ?: ""}|$norm".toByteArray())
    return bytes.joinToString("") { "%02x".format(it) }
  }
}

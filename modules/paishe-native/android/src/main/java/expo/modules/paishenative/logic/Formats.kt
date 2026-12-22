package expo.modules.paishenative.logic

import java.security.MessageDigest

/**
 * Message "formats" for the Unrecognized list: two messages with the same layout (only numbers,
 * names and UPI IDs differ) get the same key, so one fix covers all of them.
 * The JS screen uses the same two regexes (src/lib/formats.ts) to show the numbers as choices.
 */
object Formats {
  val NUMBER = Regex("\\d+(?:,\\d+)*(?:\\.\\d+)?")
  private val VPA = Regex("\\S+@\\S+")

  private val KEYWORDS = setOf(
    "a", "c", "ac", "acct", "account", "ending", "debited", "credited", "debit", "credit", "by", "for", "of", "to", "from",
    "on", "at", "in", "via", "your", "ur", "is", "has", "been", "rs", "inr", "upi", "ref", "refno", "no", "txn",
    "transaction", "info", "avl", "avbl", "bal", "balance", "available", "limit", "card", "bank", "sent", "received", "paid",
    "payment", "transfer", "transferred", "trf", "withdrawn", "atm", "neft", "imps", "rtgs", "cash", "deposited", "call",
    "not", "you", "if", "sms", "block", "dear", "customer", "user", "thank", "thanks", "the", "and", "with", "amt",
    "amount", "mob", "mobile", "dt", "date", "towards", "success", "successful", "spent", "using", "made", "purchase",
    "refund", "reversed", "cr", "dr", "total", "due", "wallet", "linked", "this", "was", "are", "its", "it", "an",
  )

  /** Text with UPI IDs replaced by "@" (so digits inside them never count as numbers). */
  fun base(text: String): String = VPA.replace(TxParser.normalize(text), " @ ")

  /** All numbers in reading order. The amount of a fixed format is numbers()[amountIndex]. */
  fun numbers(text: String): List<String> = NUMBER.findAll(base(text)).map { it.value }.toList()

  fun template(text: String): String {
    val s = NUMBER.replace(base(text), " # ").lowercase()
    val out = mutableListOf<String>()
    for (t in s.split(Regex("[^a-z#@]+"))) {
      if (t.isEmpty()) continue
      val tok = if (t == "#" || t == "@" || t in KEYWORDS) t else "*"
      if (tok == "*" && out.lastOrNull() == "*") continue
      out.add(tok)
      if (out.size >= 40) break
    }
    return out.joinToString(" ")
  }

  /** Format key = bank + layout. */
  fun key(bank: String?, text: String): String = "${bank ?: "Unknown"}|${template(text)}"

  fun amountAt(text: String, index: Int): Long? {
    val n = numbers(text).getOrNull(index) ?: return null
    val p = TxParser.toPaise(n) ?: return null
    return if (p > 0 && p < 100_000_000_00L) p else null
  }
}

/** Old (inbox) messages. */
object History {
  /** Same SMS = same sender + same time + same text. Used so scanning again never adds it twice. */
  fun smsKey(address: String?, date: Long, body: String): String {
    val raw = "sms|${address?.trim().orEmpty()}|$date|${TxParser.normalize(body)}"
    val bytes = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
    return bytes.take(16).joinToString("") { "%02x".format(it) }
  }

  /** Messages from a phone number are personal chats: never read, never stored. Banks use names like VM-SBIUPI. */
  fun isPersonal(address: String?): Boolean {
    val a = address?.trim().orEmpty()
    if (a.isEmpty()) return false
    return Regex("^\\+?[\\d\\s-]{10,}$").matches(a)
  }
}

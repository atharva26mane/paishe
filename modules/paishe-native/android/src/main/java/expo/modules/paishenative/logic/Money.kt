package expo.modules.paishenative.logic

object Money {
  /** ₹ with Indian grouping. Drops ".00". 4500 -> "₹45", 125050 -> "₹1,250.50", 10000000 -> "₹1,00,000" */
  fun format(paise: Long, symbol: Boolean = true): String {
    val neg = paise < 0
    val abs = kotlin.math.abs(paise)
    val rupees = abs / 100
    val p = abs % 100
    val s = rupees.toString()
    val grouped = if (s.length <= 3) s else {
      val last3 = s.takeLast(3)
      var rest = s.dropLast(3)
      val parts = mutableListOf<String>()
      while (rest.length > 2) { parts.add(0, rest.takeLast(2)); rest = rest.dropLast(2) }
      if (rest.isNotEmpty()) parts.add(0, rest)
      parts.joinToString(",") + "," + last3
    }
    val dec = if (p == 0L) "" else "." + p.toString().padStart(2, '0')
    return (if (neg) "-" else "") + (if (symbol) "₹" else "") + grouped + dec
  }

  /** "₹450 paid to Swiggy" / "₹30,000 received from ACME" / "₹200 refund from Amazon" */
  fun headline(type: TxType, paise: Long, who: String?): String {
    val a = format(paise)
    return when (type) {
      TxType.DEBIT -> if (who.isNullOrBlank()) "$a paid" else "$a paid to $who"
      TxType.CREDIT -> if (who.isNullOrBlank()) "$a received" else "$a received from $who"
      TxType.REFUND -> if (who.isNullOrBlank()) "$a refund" else "$a refund from $who"
    }
  }

  /** Parse user typed amount "1,250.5" -> 125050. Null if invalid or <= 0. */
  fun parseInput(text: String): Long? {
    val t = text.replace(",", "").replace("₹", "").trim()
    if (!Regex("^\\d{1,9}(\\.\\d{0,2})?$").matches(t)) return null
    val v = TxParser.toPaise(t) ?: return null
    return if (v > 0) v else null
  }
}

object OwnNames {
  private fun squash(s: String) = s.lowercase().replace(Regex("[^a-z0-9@]"), "")

  /** True if the payee looks like one of my own names (as banks write it). */
  fun matches(who: String?, names: List<String>): Boolean {
    if (who.isNullOrBlank()) return false
    val w = squash(who)
    if (w.length < 3) return false
    return names.map { squash(it) }.filter { it.length >= 3 }.any { n -> w == n || w.contains(n) || n.contains(w) }
  }
}

object NotifFilter {
  private val PAYMENT = Regex(
    "\\b(?:you\\s+(?:sent|paid)|sent\\s+you|paid\\s+you|received\\s+(?:₹|rs\\.?|inr)|payment\\s+(?:of\\s+)?(?:₹|rs\\.?\\s*)?[\\d,.]*\\s*(?:received|sent|successful|completed)|(?:₹|rs\\.?\\s*)[\\d,.]+\\s+(?:payment\\s+)?(?:received|sent|paid)|paid\\s+(?:₹|rs\\.?\\s*)[\\d,.]+\\s+to)",
    RegexOption.IGNORE_CASE,
  )

  /**
   * WhatsApp: only payment notifications. Chat messages (messaging style) are always skipped,
   * and the text must look like a payment line ("You sent ₹100 to X", "X sent you ₹300").
   */
  fun isWhatsAppPayment(title: String?, text: String?, isMessagingStyle: Boolean): Boolean {
    if (isMessagingStyle) return false
    val all = listOfNotNull(title, text).joinToString(". ")
    return TxParser.looksMoney(all) && PAYMENT.containsMatchIn(all)
  }
}

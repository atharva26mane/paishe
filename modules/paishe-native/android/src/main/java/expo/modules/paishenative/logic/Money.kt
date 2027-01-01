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
  private val TITLES = setOf("mr", "mrs", "ms", "miss", "dr", "shri", "smt", "kum", "sri")
  private fun squash(s: String) = s.lowercase().replace(Regex("[^a-z0-9]"), "")
  private fun words(s: String) = s.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() && it !in TITLES }

  /**
   * True if the payee is one of my own names as banks write it: same words in any order; titles and single-letter
   * initials may differ. Part of a name is not enough ("NAIR" or "PRIYA NAIR STORES" is not "Priya Nair"),
   * because a match takes the payment out of the totals.
   */
  fun matches(who: String?, names: List<String>): Boolean {
    if (who.isNullOrBlank()) return false
    return names.any { matchesOne(who.trim(), it.trim()) }
  }

  private fun matchesOne(who: String, own: String): Boolean {
    if (own.contains('@')) return who.equals(own, ignoreCase = true)
    val o = squash(own)
    if (o.length < 3) return false
    // "priyanair@bank" or the name written without spaces
    if (squash(who.substringBefore('@')) == o) return true
    if (who.contains('@')) return false
    val w = words(who)
    val n = words(own)
    val wl = w.filter { it.length > 1 }.sorted()
    val nl = n.filter { it.length > 1 }.sorted()
    if (nl.isEmpty() || wl != nl) return false
    val wi = w.filter { it.length == 1 }
    val ni = n.filter { it.length == 1 }
    // One name alone ("Priya K" for "Priya") could be anybody; initials must not disagree either.
    if (nl.size == 1) return wi.sorted() == ni.sorted()
    return wi.isEmpty() || ni.isEmpty() || wi.sorted() == ni.sorted()
  }
}

object NotifFilter {
  private const val AMT = "(?:₹|rs\\.?|inr)\\s*[\\d,.]*\\d"
  private val PAYMENT = Regex(
    "\\b(?:you\\s+(?:sent|paid)|sent\\s+you|paid\\s+you|received\\s+(?:₹|rs\\.?|inr)|payment\\s+(?:of\\s+)?(?:₹|rs\\.?\\s*)?[\\d,.]*\\s*(?:received|sent|successful|completed)|paid\\s+$AMT\\s+to)" +
      "|(?:₹|\\brs\\.?\\s*|\\binr\\s*)\\s*[\\d,.]+\\s+(?:payment\\s+)?(?:received|sent|paid)" +
      "|\\bpayment\\s+(?:of\\s+$AMT\\s+)?(?:to|from)\\s+.{1,60}?\\b(?:successful|completed|received)\\b",
    RegexOption.IGNORE_CASE,
  )
  /** "Sent ₹100 to X" only as the whole notification line, not inside a chat sentence. */
  private val SENT_LINE = Regex("^(?:sent|paid)\\s+$AMT\\s+to\\s+\\S", RegexOption.IGNORE_CASE)

  /**
   * WhatsApp: only payment notifications. Chat messages (messaging style) are always skipped,
   * and the text must look like a payment line ("You sent ₹100 to X", "X sent you ₹300").
   */
  fun isWhatsAppPayment(title: String?, text: String?, isMessagingStyle: Boolean): Boolean {
    if (isMessagingStyle) return false
    val all = listOfNotNull(title, text).joinToString(". ")
    if (!TxParser.looksMoney(all)) return false
    return PAYMENT.containsMatchIn(all) || listOfNotNull(title, text).any { SENT_LINE.containsMatchIn(it.trim()) }
  }

  private val PAYMENT_WORDS = Regex(
    "\\b(?:paid|sent|received|debit|credit(?!\\s+card)|payment|transfer|refund|revers(?:ed|al)|transaction|txn|auto[\\s-]?pay|auto[\\s-]?debit|mandate|withdraw|spent|deposited|purchase|deducted|charged|added\\s+to|top[\\s-]?up|topped\\s+up|upi\\b|success|cash\\s?back)",
    RegexOption.IGNORE_CASE,
  )

  /** An unclear app notification that talks about a payment (kept for review), not an app advert. */
  fun isPaymentLike(text: String): Boolean = PAYMENT_WORDS.containsMatchIn(text)

  private val APP_TITLE = Regex(
    "^(?:google\\s+pay|g\\s?pay|phonepe|whatsapp(?:\\s+(?:business|pay|payments))?|paytm|bhim(?:\\s+upi)?|amazon(?:\\s+pay)?|yono(?:\\s+sbi|\\s+lite)?|yono\\s+lite\\s+sbi|sbi|icici(?:\\s+bank)?|imobile(?:\\s+pay)?|cred)$",
    RegexOption.IGNORE_CASE,
  )

  /** Title + body for the parser. A title that is only an app name, or is repeated in the body, is left out. */
  fun combine(title: String?, body: String?): String {
    val t = title?.trim().orEmpty()
    val b = body?.trim().orEmpty()
    if (b.isEmpty()) return t
    if (t.isEmpty() || APP_TITLE.matches(t.trimEnd('.', ':', '!')) || b.startsWith(t, ignoreCase = true)) return b
    return if (t.last() in ".!?:") "$t $b" else "$t. $b"
  }
}

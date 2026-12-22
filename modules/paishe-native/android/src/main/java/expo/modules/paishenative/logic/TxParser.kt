package expo.modules.paishenative.logic

/**
 * Pure transaction parser. No Android imports, so it runs in plain JVM unit tests.
 *
 * Input: message text + sender + source + time.
 * Output: [ParseResult]. Use [TxParser.parse] when you only want "transaction or null".
 */

enum class TxType { DEBIT, CREDIT, REFUND }

object Sources {
  const val SMS = "SMS"
  const val NOTIFICATION = "NOTIFICATION"
  const val MANUAL = "MANUAL"
}

/** Role tags for special categories / sources (kept even if the user renames them). */
object Roles {
  const val CASHBACK = "CASHBACK"
  const val SELF_TRANSFER = "SELF_TRANSFER"
  const val CASH = "CASH"
  const val FRIEND_PAID_BACK = "FRIEND_PAID_BACK"
  const val SENT_TO_FRIEND = "SENT_TO_FRIEND"
  const val REFUND = "REFUND"
  const val SALARY = "SALARY"
}

data class ParsedTx(
  val type: TxType,
  val amountPaise: Long,
  val merchantOrPerson: String?,
  val accountLast4: String?,
  val upiRef: String?,
  val balanceAfterPaise: Long?,
  val rawText: String,
  val source: String,
  val sender: String?,
  val time: Long,
  /** Role of a category/source we suggest (e.g. CASHBACK, CASH). Null if no suggestion. */
  val suggestedRole: String? = null,
)

sealed class ParseResult {
  data class Tx(val tx: ParsedTx) : ParseResult()
  data class Ignored(val reason: String) : ParseResult()
  /** Looks money-related but we can't classify it confidently. */
  object Unrecognized : ParseResult()
  /** Not about money at all. */
  object NotMoney : ParseResult()
}

object TxParser {

  /** Plan signature: returns the transaction, or null when it is not a transaction. */
  fun parse(text: String, sender: String?, source: String, time: Long): ParsedTx? =
    (classify(text, sender, source, time) as? ParseResult.Tx)?.tx

  private const val CUR = "(?:rs\\.?|inr|₹)"
  // Indian / western grouping: 1,00,000.00 or 1,250.50 or 500 or 45.00
  private const val NUM = "(\\d{1,3}(?:,\\d{2,3})+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?)"
  private val IC = setOf(RegexOption.IGNORE_CASE)

  private val CUR_AMOUNT = Regex("(?<![a-z0-9])$CUR\\s*[:.]?\\s*$NUM(?![\\d])", IC)
  private val AMOUNT_CUR = Regex("(?<![\\d.,])$NUM\\s*(?:/-|rs\\b|inr\\b)", IC)
  private val PHRASE_AMOUNT = Regex(
    "\\b(?:debited|credited|withdrawn|deducted|refunded|reversed|spent|paid|sent|received|transferred|deposited|adjusted)\\s+(?:by|for|of|with|amount)?\\s*[:]?\\s*$NUM(?![\\d])",
    IC,
  )
  private val GENERIC_BY_DECIMAL = Regex("\\b(?:by|for|of|with)\\s+\\d[\\d,]*\\.\\d{2}\\b", IC)

  private val BALANCE = Regex(
    "(?:avl\\.?\\s*bal(?:ance)?|avlbl\\.?\\s*amt|available\\s+balance|avail(?:able)?\\.?\\s*bal|avbl\\.?\\s*bal|total\\s+bal(?:ance)?|\\bbal(?:ance)?|avl\\.?\\s*limit|avl\\.?\\s*lmt|available\\s+limit|avail(?:able)?\\s+limit)" +
      "\\s*(?:is|:|-|\\.)?\\s*(?:is)?\\s*(?:$CUR)?\\s*[:.]?\\s*$NUM",
    IC,
  )

  private val OTP = Regex("\\b(?:otp|one[\\s-]?time\\s+password|verification\\s+code|security\\s+code|passcode)\\b", IC)
  private val REQUEST = Regex(
    "\\b(?:has\\s+requested|requested\\s+(?:money|you|$CUR)|requesting|collect\\s+request|payment\\s+request|money\\s+request|request\\s+of\\s+$CUR|sent\\s+you\\s+a\\s+request)",
    IC,
  )
  private val FAILED = Regex(
    "\\b(?:failed|declined|unsuccessful|not\\s+successful|could\\s+not\\s+be\\s+(?:processed|completed)|was\\s+not\\s+processed|rejected|timed\\s+out|insufficient)\\b",
    IC,
  )
  private val FUTURE = Regex(
    "\\b(?:will|to|would|shall|is\\s+going\\s+to|scheduled\\s+to)\\s+be\\s+(?:auto[\\s-]?)?(?:debited|credited|deducted|charged|paid|processed|refunded|reversed|transferred)\\b" +
      "|\\bauto[\\s-]?(?:debit|pay)\\b[^.]*\\bscheduled\\b|\\bscheduled\\b|\\bupcoming\\b|\\breminder\\b" +
      "|\\bbill\\b[^.]{0,40}\\b(?:generated|is\\s+due)\\b|\\bstatement\\b|\\bdue\\s+date\\b|\\bis\\s+due\\b|\\bdue\\s+on\\b|\\bdue\\s+by\\b|\\bamount\\s+due\\b|\\bamt\\s+due\\b|\\bminimum\\s+due\\b|\\bmin\\.?\\s+amount\\s+due\\b",
    IC,
  )
  private val PROMO = Regex(
    "\\b(?:offers?|cashback\\s+up\\s*to|get\\s+up\\s*to|up\\s*to\\s+$CUR|win|won|congratulations|pre[\\s-]?approved|loan|credit\\s+limit|limit\\s+(?:has\\s+been\\s+)?increased|apply\\s+now|eligible|use\\s+code|coupon|discount|voucher|reward\\s+points|t&c)\\b|\\d+\\s*%\\s*(?:off|cashback)|\\bflat\\s+\\d+\\s*%",
    IC,
  )
  private val BALANCE_ONLY = Regex(
    "\\b(?:avl\\.?\\s*bal|available\\s+balance|avbl\\.?\\s*bal|balance\\s+in|balance\\s+is|bal\\s+is|account\\s+balance)\\b",
    IC,
  )

  private val PAST_VERB = Regex(
    "\\b(?:debited|credited|spent|withdrawn|deducted|refunded|reversed|deposited|received|transferred|sent|paid|added\\s+to|purchased)\\b",
    IC,
  )
  private val NOT_PAST_BEFORE = Regex(
    "(?:\\b(?:will|to|would|shall|may|can|could|might|going\\s+to)\\s+(?:be|get)\\s*|\\bif\\s+(?:any\\s+)?(?:amount\\s+)?(?:is\\s+)?|\\bany\\s+amount\\s+|\\bbe\\s+)$",
    IC,
  )

  private val REFUND_WORD = Regex("\\b(?:refund(?:ed)?|reversed|reversal)\\b", IC)
  private val CASHBACK = Regex("\\bcash\\s?back\\b", IC)

  // "Acct XX497 debited", "A/cX6337 credited", "A/C XXXXX6337 has a credit by"
  private val ACCOUNT_THEN_VERB = Regex(
    "(?:\\ba/c|\\bac\\b|\\bacct\\b|\\baccount\\b|\\bcard\\b)(?:\\s*(?:no\\.?|number))?\\s*[:.]?\\s*[x*.\\-]*\\s*\\d{2,}[^.;]{0,25}?\\b(debited|credited|debit|credit)\\b",
    IC,
  )
  // "debited from your A/c", "credited to A/c", "Received Rs.2000.00 in your Kotak Bank AC"
  private val VERB_THEN_ACCOUNT = Regex(
    "\\b(debited|credited|deposited|withdrawn|transferred|received|sent|spent)\\b[^.;]{0,45}?\\b(from|to|in|into|on)\\s+(?:your\\s+|ur\\s+)?[^.;]{0,25}?(?:\\ba/c|\\bac\\b|\\bacct\\b|\\baccount\\b|\\bcard\\b)",
    IC,
  )
  private val CREDIT_PHRASES = Regex(
    "\\b(?:paid\\s+you|sent\\s+you|received|credited|deposited|added\\s+to|money\\s+received|payment\\s+received)\\b",
    IC,
  )
  private val DEBIT_PHRASES = Regex(
    "\\b(?:debited|spent|sent|paid|withdrawn|withdrawal|wdl|deducted|purchase|txn\\s+of|transaction\\s+of|transferred\\s+to|payment\\s+of|debit)\\b",
    IC,
  )

  private val ACCOUNT = Regex(
    "(?:\\ba/c|\\bac\\b|\\bacct\\b|\\baccount\\b|\\bcard\\b)(?:\\s*(?:no\\.?|number|ending(?:\\s*(?:with|in))?))?\\s*[:.]?\\s*(?:[x*.\\-]+\\s*)?(\\d{3,})",
    IC,
  )
  private val CARD_ENDING = Regex("\\bending\\s*(?:with|in)?\\s*[x*]*(\\d{3,4})\\b", IC)

  private val REF_PATTERNS = listOf(
    Regex("\\b(?:upi|imps|neft|rtgs)/(?:[a-z0-9]{2,4}/)?(\\d{10,16})", IC),
    Regex(
      "(?:\\bupi\\s*transaction\\s*id|\\bupi\\s*ref(?:erence)?(?:\\s*no\\.?)?|\\bupi\\b|\\brefno|\\bref(?:erence)?\\.?(?:\\s*(?:no|number|#|id))?\\.?|\\brrn|\\butr|\\btxn\\s*id|\\btransaction\\s*(?:id|number))\\s*[:.\\-/#]?\\s*(\\d{10,16})\\b",
      IC,
    ),
  )

  fun classify(text: String, sender: String?, source: String, time: Long): ParseResult {
    val norm = normalize(text)
    if (norm.isEmpty()) return ParseResult.NotMoney
    val lower = norm.lowercase()

    val looksMoney = looksMoney(norm)
    val past = hasPastVerb(lower)

    if (OTP.containsMatchIn(lower) && !past) return ParseResult.Ignored("otp")
    if (REQUEST.containsMatchIn(lower)) return ParseResult.Ignored("request")

    val refundPast = hasPastMatch(lower, REFUND_WORD)
    if (FAILED.containsMatchIn(lower) && !refundPast) return ParseResult.Ignored("failed")
    if (FUTURE.containsMatchIn(lower) && !past) return ParseResult.Ignored("future")
    if (PROMO.containsMatchIn(lower) && !past) return ParseResult.Ignored("promo")

    val type = detectType(norm, lower, refundPast)
    if (type == null) {
      if (BALANCE_ONLY.containsMatchIn(lower) && !past) return ParseResult.Ignored("balance")
      return if (looksMoney) ParseResult.Unrecognized else ParseResult.NotMoney
    }

    val balanceSpans = BALANCE.findAll(norm).map { it.groups[1]!!.range }.toList()
    val amount = pickAmount(norm, balanceSpans) ?: return if (looksMoney) ParseResult.Unrecognized else ParseResult.NotMoney
    if (amount <= 0L) return ParseResult.Unrecognized

    val balanceAfter = BALANCE.find(norm)?.groups?.get(1)?.value?.let { toPaise(it) }
    val account = findAccount(norm)
    val ref = findRef(norm)
    val merchant = findMerchant(norm, lower, type)

    var role: String? = null
    if (type == TxType.CREDIT && CASHBACK.containsMatchIn(lower)) role = Roles.CASHBACK
    if (type == TxType.DEBIT && Regex("\\batm\\b|\\bwdl\\b|withdrawn|withdrawal|cash\\s+withdraw", IC).containsMatchIn(lower) &&
      Regex("\\batm\\b|\\bcash\\b|\\bwdl\\b", IC).containsMatchIn(lower)
    ) role = Roles.CASH
    if (type == TxType.REFUND) role = Roles.REFUND

    val finalMerchant = when {
      role == Roles.CASH && (merchant == null || merchant.uppercase().startsWith("ATM")) -> "ATM cash"
      else -> merchant
    }

    return ParseResult.Tx(
      ParsedTx(
        type = type,
        amountPaise = amount,
        merchantOrPerson = finalMerchant,
        accountLast4 = account,
        upiRef = ref,
        balanceAfterPaise = balanceAfter,
        rawText = text,
        source = source,
        sender = sender,
        time = time,
        suggestedRole = role,
      ),
    )
  }

  fun normalize(text: String): String =
    text.replace('\u00A0', ' ').replace('\u202F', ' ').replace(Regex("[\\r\\n\\t]+"), " ")
      .replace(Regex("\\s{2,}"), " ").trim()

  /** True if the text contains an amount: Rs/INR/₹ amount, or "debited by 45.00" style. */
  fun looksMoney(text: String): Boolean {
    val norm = normalize(text)
    return CUR_AMOUNT.containsMatchIn(norm) || AMOUNT_CUR.containsMatchIn(norm) ||
      PHRASE_AMOUNT.findAll(norm).any { amountLooksValid(it.groups[1]!!.value, tagged = false) } ||
      GENERIC_BY_DECIMAL.containsMatchIn(norm)
  }

  private fun hasPastVerb(lower: String): Boolean = hasPastMatch(lower, PAST_VERB)

  private fun hasPastMatch(lower: String, rx: Regex): Boolean =
    rx.findAll(lower).any { m ->
      val before = lower.substring(maxOf(0, m.range.first - 25), m.range.first)
      !NOT_PAST_BEFORE.containsMatchIn(before)
    }

  private fun detectType(norm: String, lower: String, refundPast: Boolean): TxType? {
    if (refundPast) return TxType.REFUND

    // 1) Verb attached right after my account: "Acct XX497 debited", "A/c X6337 credited by"
    val acctVerb = ACCOUNT_THEN_VERB.find(norm)
    // 2) Verb then my account: "credited to your A/c", "Sent Rs.250 From HDFC Bank A/C"
    val verbAcct = VERB_THEN_ACCOUNT.find(norm)

    val candidates = mutableListOf<Pair<Int, TxType>>()
    acctVerb?.let { m ->
      val v = m.groupValues[1].lowercase()
      candidates.add(m.range.first to if (v.startsWith("debit")) TxType.DEBIT else TxType.CREDIT)
    }
    verbAcct?.let { m ->
      val v = m.groupValues[1].lowercase()
      val prep = m.groupValues[2].lowercase()
      val t = when (v) {
        "debited", "withdrawn", "sent", "spent" -> TxType.DEBIT
        "credited", "deposited", "received" -> TxType.CREDIT
        "transferred" -> if (prep == "from") TxType.DEBIT else TxType.CREDIT
        else -> null
      }
      if (t != null && !isNotPast(lower, m.range.first)) candidates.add(m.range.first to t)
    }
    if (candidates.isNotEmpty()) return candidates.minByOrNull { it.first }!!.second

    // 3) App notification style
    if (Regex("\\b(?:paid|sent)\\s+you\\b", IC).containsMatchIn(lower)) return TxType.CREDIT
    if (Regex("\\b(?:you\\s+(?:paid|sent)|paid\\s+(?:$CUR\\s*$NUM\\s+)?to|sent\\s+(?:$CUR\\s*$NUM\\s+)?to|payment\\s+(?:of\\s+$CUR\\s*$NUM\\s+)?to\\b[^.]*\\bsuccessful)", IC).containsMatchIn(lower)) return TxType.DEBIT

    // 4) Earliest past debit vs credit keyword
    val credit = firstPast(lower, CREDIT_PHRASES)
    val debit = firstPast(lower, DEBIT_PHRASES)
    return when {
      credit == null && debit == null -> null
      credit == null -> TxType.DEBIT
      debit == null -> TxType.CREDIT
      credit < debit -> TxType.CREDIT
      else -> TxType.DEBIT
    }
  }

  private fun isNotPast(lower: String, start: Int): Boolean {
    val before = lower.substring(maxOf(0, start - 25), start)
    return NOT_PAST_BEFORE.containsMatchIn(before)
  }

  private fun firstPast(lower: String, rx: Regex): Int? =
    rx.findAll(lower).firstOrNull { !isNotPast(lower, it.range.first) }?.range?.first

  private fun amountLooksValid(num: String, tagged: Boolean): Boolean {
    val intPart = num.substringBefore('.')
    val hasComma = intPart.contains(',')
    val digits = intPart.replace(",", "")
    if (digits.isEmpty()) return false
    if (digits.length > 9) return false
    if (tagged) return true
    // Without Rs/INR/₹: must have decimals or commas, or be short (not a phone/ref number)
    return num.contains('.') || hasComma || digits.length <= 6
  }

  private fun overlaps(r: IntRange, spans: List<IntRange>) = spans.any { it.first <= r.last && r.first <= it.last }

  private fun pickAmount(norm: String, balanceSpans: List<IntRange>): Long? {
    val tagged = (CUR_AMOUNT.findAll(norm) + AMOUNT_CUR.findAll(norm))
      .map { it.groups[1]!! }
      .filter { !overlaps(it.range, balanceSpans) && amountLooksValid(it.value, tagged = true) }
      .sortedBy { it.range.first }
      .toList()
    if (tagged.isNotEmpty()) return toPaise(tagged.first().value)
    val phrase = PHRASE_AMOUNT.findAll(norm).map { it.groups[1]!! }
      .filter { !overlaps(it.range, balanceSpans) && amountLooksValid(it.value, tagged = false) }
      .firstOrNull()
    return phrase?.let { toPaise(it.value) }
  }

  fun toPaise(num: String): Long? {
    val clean = num.replace(",", "").replace("₹", "").trim()
    val parts = clean.split('.')
    return try {
      val rupees = parts[0].ifEmpty { "0" }.toLong()
      val paise = if (parts.size > 1) parts[1].padEnd(2, '0').take(2).toLong() else 0L
      rupees * 100 + paise
    } catch (e: NumberFormatException) {
      null
    }
  }

  private fun findAccount(norm: String): String? {
    CARD_ENDING.find(norm)?.let { return it.groupValues[1].takeLast(4) }
    for (m in ACCOUNT.findAll(norm)) {
      val d = m.groupValues[1]
      if (d.length > 18) continue
      return d.takeLast(4)
    }
    return null
  }

  private fun findRef(norm: String): String? {
    for (rx in REF_PATTERNS) rx.find(norm)?.let { return it.groupValues[1] }
    return null
  }

  // ---------- merchant / person ----------

  private val STOP_WORDS = setOf(
    "your", "you", "your a/c", "a/c", "ac", "acct", "account", "upi", "neft", "imps", "rtgs", "mob bk", "mobile banking",
    "transfer", "bank", "the", "atm", "pos", "net banking", "ecom", "card", "self",
  )

  private fun clean(raw: String?): String? {
    if (raw == null) return null
    var s = raw.trim().trim('.', ',', ';', ':', '-', '(', ')', '/', '*', ' ')
    s = s.replace(Regex("\\s{2,}"), " ")
    if (s.length < 2) return null
    val low = s.lowercase()
    if (low in STOP_WORDS) return null
    if (Regex("(?:\\brs\\.?|\\binr|₹)\\s*\\d", IC).containsMatchIn(s)) return null
    if (Regex("^(?:neft|imps|upi|rtgs|nach|ach)\\b", IC).containsMatchIn(s)) return null
    if (Regex("^(?:your|ur|a/c|ac\\b|acct|account|card|upi/|imps/|neft/|vpa\\s*$)", IC).containsMatchIn(s)) return null
    if (Regex("^\\d").containsMatchIn(s)) return null
    if (Regex("\\b(?:a/c|acct|account)\\b", IC).containsMatchIn(s)) return null
    val letters = s.count { it.isLetter() }
    val digits = s.count { it.isDigit() }
    if (!s.contains('@') && digits > letters) return null
    if (letters < 2) return null
    if (s.length > 40) s = s.take(40).trim()
    return s
  }

  private fun first(norm: String, vararg rxs: Regex): String? {
    for (rx in rxs) {
      for (m in rx.findAll(norm)) {
        val c = clean(m.groupValues[1])
        if (c != null) return c
      }
    }
    return null
  }

  private const val END = "(?=\\s+(?i:on|via|ref|refno|upi|thru|from|has|is|using|not|avl|bal|info|dated|-\\s)\\b|\\s*[.,(;!]|\\s+-|$)"

  private val SBI_TRF_TO = Regex("\\btrf\\s+to\\s+(.+?)$END", IC)
  private val SBI_TRF_FROM = Regex("\\btrf\\s+from\\s+(.+?)$END", IC)
  private val ICICI_PAYEE = Regex(";\\s*(.+?)\\s+credited\\b", IC)
  private val VPA = Regex("\\bvpa\\s*:?\\s*([\\w.\\-]+@[\\w.\\-]+)", IC)
  private val TO_VPA = Regex("\\bto:?\\s+([\\w.\\-]+@[a-z][\\w]*)", IC)
  private val FROM_VPA = Regex("\\b(?:from|by)\\s+([\\w.\\-]+@[a-z][\\w]*)", IC)
  private val UPI_PATH = Regex("\\b(?:upi|imps|neft)/(?:[a-z0-9]{2,4}/)?\\d{6,}/([^/.\\n]+?)(?=/|\\.\\s|\\.$|\\s+(?i:not|bal|avl|ref)\\b|\\s+-|$)", IC)
  private val PAID_TO = Regex("\\b(?:paid|sent|transferred|payment)\\s+(?:of\\s+)?(?:$CUR\\s*$NUM\\s+)?to:?\\s+(.+?)$END", IC)
  private val GENERIC_TO = Regex("\\bto:?\\s+([A-Za-z][^.,(;]*?)$END", IC)
  private val AT_MERCHANT = Regex("\\b(?i:at|on)\\s+([A-Z][A-Z0-9&*'\\-]*(?:\\s+[A-Z0-9&*'\\-]+)*)(?=\\s+(?i:on|declined|not|avl|via|using|for)\\b|\\.\\s|\\.$|,|\\s*$)")
  private val PAID_YOU = Regex("^(.+?)\\s+(?:paid|sent)\\s+you\\b", IC)
  private val FROM_BY = Regex("\\b(?:from|by)\\s+([A-Za-z][^.,(;]*?)$END", IC)
  private val INFO = Regex("\\binfo\\s*:?\\s*([^\\s][^\\n]*?)(?=\\.\\s|\\.$|$)", IC)

  private fun fromInfo(norm: String): String? {
    val m = INFO.find(norm) ?: return null
    val parts = m.groupValues[1].split('-', '/').map { it.trim() }.filter { it.isNotEmpty() }
    for (p in parts.asReversed()) {
      val letters = p.count { it.isLetter() }
      val digits = p.count { it.isDigit() }
      if (letters >= 3 && digits <= 2 && p.contains(' ')) return clean(p)
    }
    for (p in parts.asReversed()) {
      val letters = p.count { it.isLetter() }
      val digits = p.count { it.isDigit() }
      if (letters >= 3 && digits == 0 && p.lowercase() !in setOf("neft", "imps", "upi", "rtgs", "cr", "dr", "p2a", "p2m")) return clean(p)
    }
    return null
  }

  /** Payee / payer for a message whose type is already known (used by Unrecognized format fixes). */
  fun merchantFor(text: String, type: TxType): String? {
    val norm = normalize(text)
    return try {
      findMerchant(norm, norm.lowercase(), type)
    } catch (e: Exception) {
      null
    }
  }

  private fun findMerchant(norm: String, lower: String, type: TxType): String? {
    return if (type == TxType.DEBIT) {
      first(norm, SBI_TRF_TO, ICICI_PAYEE, VPA, TO_VPA, UPI_PATH, PAID_TO)
        ?: atMerchant(norm)
        ?: first(norm, GENERIC_TO)
        ?: fromInfo(norm)
    } else {
      first(norm, SBI_TRF_FROM, PAID_YOU, VPA, FROM_VPA, UPI_PATH, FROM_BY)
        ?: fromInfo(norm)
        ?: if (type == TxType.REFUND) atMerchant(norm) else null
    }
  }

  private fun atMerchant(norm: String): String? {
    for (m in AT_MERCHANT.findAll(norm)) {
      val c = clean(m.groupValues[1]) ?: continue
      if (c.uppercase().matches(Regex("(?:HDFC|ICICI|SBI|AXIS|KOTAK).*BANK.*"))) continue
      return c
    }
    return null
  }
}

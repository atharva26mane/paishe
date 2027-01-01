package expo.modules.paishenative.logic

import java.util.Calendar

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
  /** "UTR" when [upiRef] holds a bank reference (UPI ref / RRN / UTR / NEFT ref). Null when there is none. */
  val refKind: String? = null,
  /** An app's own transaction id (PhonePe "T...", "Transaction ID: ..."). Never comparable with a UTR. */
  val appTxnId: String? = null,
  /** Start of the day printed in the message (local time zone), or null if no believable date is printed. */
  val msgDate: Long? = null,
  /** SMS whose sender isn't a known bank / wallet / payment header. */
  val unknownSender: Boolean = false,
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
  // Indian / western grouping: 1,00,000.00 or 1,250.50 or 500 or 45.00. Odd shapes ("1.525", "500,21") are not read.
  private const val NUM_RAW = "(?:\\d{1,3}(?:,\\d{2,3})*,\\d{3}(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2}|(?!,\\d)))(?!\\d|\\.\\d)"
  private const val NUM = "($NUM_RAW)"
  /** An amount with a currency, not captured. */
  private const val TAG = "$CUR\\s*[:.]?\\s*$NUM_RAW"
  /** Any character up to the end of the sentence (the dot in "45.00", "K. Patil" or "Fake Pvt. Ltd. was" is not an end). */
  private const val IN_SENTENCE = "(?:(?![.;!](?:\\s|$)).|(?<=\\b(?:[a-z]|dr|mr|mrs|ms|st|shri|smt|prof|pvt|ltd|co))\\.)"
  private val IC = setOf(RegexOption.IGNORE_CASE)
  private fun rx(p: String) = Regex(p, IC)

  // ---------- amounts ----------

  private val CUR_AMOUNT = rx("(?<![a-z0-9])$CUR\\s*[:.]?\\s*$NUM")
  // "500 Rs", "500/-". Not "XX111 Rs 500": a number whose Rs belongs to the next number is not an amount.
  private val AMOUNT_CUR = rx("(?<![\\w.,*/\\-])$NUM\\s*(?:/-|(?:rs\\b|inr\\b|₹)(?!\\s*[:.]?\\s*\\d))")
  /** "debited by 45.00": group 1 = verb, 2 = number. Dates ("21Dec", "21-12") and times are not numbers here. */
  private val PHRASE_AMOUNT = rx(
    "\\b(debited|credited|withdrawn|deducted|refunded|reversed|spent|paid|sent|received|transferred|deposited|adjusted)\\s+(?:by|for|of|with|amount)?\\s*[:]?\\s*$NUM(?![a-z]|[/:\\-]\\w)",
  )
  /** "debited by 4500000": too long to trust without Rs or commas, but it must reach the review list. */
  private val LONG_AMOUNT = rx("\\b(?:debited|credited|withdrawn|deducted)\\s+(?:by|for|of|with)\\s*:?\\s*\\d{7,}(?!\\d)")
  private val GENERIC_BY_DECIMAL = rx("\\b(?:by|for|of|with)\\s+\\d[\\d,]*\\.\\d{2}\\b")
  private val FOREIGN = rx("(?:\\b(?:usd|eur|gbp|aed|sgd|aud|cad|jpy|thb)|[$€£])\\s*\\d")
  /** "1.5 lakh", "5k": rounded words, not an exact amount. */
  private val SCALE = rx("^(?:\\s*(?:lakhs?|lacs?|crores?|thousand|million)\\b|(?:k|l)\\b)")

  private val BALANCE = rx(
    "(?:avl\\.?\\s*bal(?:ance)?|avlbl\\.?\\s*amt|available\\s+balance|avail(?:able)?\\.?\\s*bal|avbl\\.?\\s*bal|total\\s+bal(?:ance)?|\\bbal(?:ance)?|avl\\.?\\s*(?:cr\\.?\\s*)?limit|avl\\.?\\s*lmt|available\\s+(?:credit\\s+)?limit|avail(?:able)?\\s+limit|\\boutstanding)" +
      "(?:\\s+(?:in|of|for|on|after)\\b[^.;₹]{0,40}?\\bis)?" +
      "\\s*(?:is|:|-|\\.)?\\s*(?:is)?\\s*(?:$CUR)?\\s*[:.]?\\s*$NUM",
  )

  // ---------- what kind of message ----------

  /**
   * Help text and conditions say nothing about what happened: "If txn failed call ...", "ignore if paid",
   * "when a friend has paid", "Not you? ...". They are cut before deciding.
   */
  private val CONDITION = rx("(?<!\\b(?:to|from|at)\\s)(?<!\\byou\\s(?:paid|sent)\\s)\\b(?:if|in\\s+case|when|whenever|once|until|unless|not\\s+(?:you|u|done\\s+by\\s+(?:you|u))\\s*\\?)(?!\\w).*?(?=[.;!](?:\\s|$)|$)")

  /** The part of [CONDITION] that is never about a payment that happened. */
  private val IF_PART = rx("\\b(?:if|in\\s+case|until|unless|not\\s+(?:you|u|done\\s+by\\s+(?:you|u))\\s*\\?)(?!\\w).*?(?=[.;!](?:\\s|$)|$)")

  private val OTP = rx("\\b(?:otp|one[\\s-]?time\\s+password|verification\\s+code|security\\s+code|passcode)\\b")
  /** The message hands over a code ("456789 is the OTP for ...", "OTP is 482910"), so nothing has been paid yet. */
  private val OTP_DELIVERY = rx(
    "\\b\\d{4,8}\\s+is\\s+(?:the\\s+|your\\s+)?(?:\\w+\\s+){0,3}(?:otp|one[\\s-]?time\\s+password|verification\\s+code|security\\s+code|passcode)\\b" +
      "|\\b(?:otp|one[\\s-]?time\\s+password|verification\\s+code|security\\s+code|passcode)\\b(?:\\s+for\\b.{0,100}?)?\\s*(?:is|:|-)\\s*\\d{4,8}\\b",
  )
  private val REQUEST = rx(
    "\\b(?:has\\s+requested|requested\\s+(?:money|you|by|$CUR)|requests?\\s+$CUR|requesting|collect\\s+request|payment\\s+request|money\\s+request(?:ed)?|request\\s+(?:of|for)\\s+$CUR|sent\\s+you\\s+a\\s+request|request\\s+(?:has\\s+been\\s+|was\\s+|is\\s+)?sent)",
  )
  /** "Your request for Rs 200 was paid by X": money may have come in, so it must be seen. */
  private val REQUEST_PAID = rx("\\brequest\\b$IN_SENTENCE{0,80}?\\b(?:was|is|has\\s+been)\\s+paid\\b")
  private val FAILED = rx(
    "\\b(?:failed|declined|unsuccessful|not\\s+successful|could\\s+not\\s+be\\s+(?:processed|completed)|was\\s+not\\s+processed|rejected|timed\\s+out|insufficient)\\b",
  )
  private val PENDING = rx(
    "\\b(?:pending|processing(?!\\s+(?:fees?|charges?))|in\\s+progress|in\\s+process|under\\s+process|being\\s+processed|initiated|awaiting|on\\s+(?:the|its)\\s+way|(?:in|within)\\s+\\d+(?:\\s*(?:-|to)\\s*\\d+)?\\s+(?:working\\s+|business\\s+|bank\\s+)?(?:days?|hours?|hrs?|min(?:ute)?s?))\\b",
  )
  private val BLOCKED = rx("\\b(?:blocked|on\\s+hold|lien\\s+marked|hotlisted)\\b")
  private val MANDATE_SETUP = rx(
    "\\b(?:e-?mandate|mandate|auto[\\s-]?pay|standing\\s+instruction)\\b$IN_SENTENCE{0,80}?\\b(?:created|registered|set\\s?-?up|activated|enabled|approved|revoked|cancelled|modified|paused|authori[sz]ed)\\b",
  )
  private const val MOVED = "(?:debited|credited|deducted|charged|paid|processed|refunded|reversed|transferred)"
  private val FUTURE = rx(
    "(?:\\b(?:will|would|shall)|'ll)\\s+(?:\\w+\\s+){0,3}?(?:be|get)\\s+(?:auto(?:matically)?[\\s-]*)?$MOVED\\b" +
      "|\\b(?:to|is\\s+going\\s+to|scheduled\\s+to)\\s+be\\s+(?:auto(?:matically)?[\\s-]*)?$MOVED\\b" +
      "|\\bauto[\\s-]?(?:debit|pay)\\b[^.]*\\bscheduled\\b|\\bscheduled\\b|\\bupcoming\\b|\\breminder\\b" +
      "|\\bbill\\b[^.]{0,40}\\b(?:generated|is\\s+due)\\b|\\bstatement\\b|\\bdue\\s+date\\b|\\bis\\s+due\\b|\\bdue\\s+on\\b|\\bdue\\s+by\\b|\\bamount\\s+due\\b|\\bamt\\s+due\\b|\\bminimum\\s+due\\b|\\bmin\\.?\\s+amount\\s+due\\b",
  )
  private val LIMIT = rx(
    "\\b(?:daily|monthly|spend(?:ing)?|card|txn|transaction|withdrawal|upi|purchase)\\s+limit\\b|\\blimit\\s+(?:has\\s+been\\s+|is\\s+|was\\s+)?(?:set|changed|updated|modified|revised|now)\\b",
  )
  private val PROMO = rx(
    "\\b(?:offers?|cashback\\s+up\\s*to|get\\s+up\\s*to|up\\s*to\\s+$CUR|win|won|congratulations|pre[\\s-]?approved|loan|credit\\s+limit|limit\\s+(?:has\\s+been\\s+)?increased|apply\\s+now|eligible|use\\s+code|coupon|discount|voucher|reward\\s+points|t&c" +
      "|(?:get|earn|grab|claim)\\s+(?:flat\\s+|extra\\s+)?cash\\s?back|refer\\s+(?:a\\s+|your\\s+)?friends?|invite\\s+(?:a\\s+|your\\s+)?friends?)\\b|\\d+\\s*%\\s*(?:off|cashback)|\\bflat\\s+\\d+\\s*%" +
      "|\\b(?:get|earn|grab|claim|add)\\s+(?:flat\\s+|extra\\s+)?$CUR\\s*\\d",
  )
  /** Bait in a "credited" SMS from a sender we don't know. */
  private val BAIT = rx("\\b(?:congratulations|congrats|claim|won|winner|lottery|prize|lucky|kyc|click|bonus|jackpot|loan|apply\\s+now)\\b|https?://|\\bwww\\.|\\b[a-z0-9-]+\\.[a-z]{2,6}/\\S")
  private val BALANCE_ONLY = rx(
    "\\b(?:avl\\.?\\s*bal|available\\s+balance|avbl\\.?\\s*bal|balance\\s+in|balance\\s+is|bal\\s+is|account\\s+balance)\\b",
  )
  /** "You spent Rs 12,000 this month": a summary, not one payment. */
  private val SUMMARY = rx("\\b(?:spent|paid|sent|received)\\b$IN_SENTENCE{0,60}\\b(?:this|last|past)\\s+(?:week|month|year)\\b|\\bso\\s+far\\b")
  private val SUSPICIOUS = rx("\\b(?:suspicious|unusual|verify|confirm|reply|attempt(?:ed)?)\\b")

  // ---------- did it really happen ----------

  private val PAST_VERB = rx(
    "\\b(?:debited|credited|spent|withdrawn|deducted|refunded|reversed|deposited|received|transferred|sent|paid|added\\s+to|purchased)\\b",
  )
  /** Words just before the verb that mean it has not happened ("will be auto", "not", "any amount", "request"). */
  private val NOT_PAST_BEFORE = rx(
    "(?:\\b(?:be|get|being|getting)\\s+(?:(?:auto|automatically|successfully|directly|instantly|also)[\\s-]+)*" +
      "|\\b(?:not|never|isn't|wasn't|cannot)\\s+(?:yet\\s+)?(?:been\\s+|be\\s+)?|\\bhasn't\\s+been\\s+" +
      "|\\bany\\s+(?:amount|money)\\s+(?:already\\s+)?" +
      "|\\blast\\s+(?:bill\\s+|amount\\s+)?" +
      "|\\b(?:request|otp|link|code|sms|message|e-?mail|reminder|invite|notification)\\s+(?:has\\s+been\\s+|was\\s+|is\\s+)?(?:successfully\\s+)?)$",
  )
  private val NOT_PAST_AFTER = rx("^\\s*,?\\s*(?:amount\\s+)?(?:will|shall|to)\\s+(?:be|get)\\b|^\\s+(?:in|within)\\s+\\d+\\s*(?:min|hour|hr|day|sec)")
  private val WILL_COME_BACK = rx("^$IN_SENTENCE{0,70}?\\bwill\\s+be\\s+(?:refunded|reversed|returned|credited)\\b")
  private val NOT_MONEY_AFTER = mapOf(
    "sent" to rx("^\\s+to\\s+your\\s+(?:registered|regd|mobile|phone|e-?mail|number)\\b|^\\s+(?:you\\s+)?(?:an?\\s+)?(?:new\\s+)?(?:(?:upi|payment|money|collect)\\s+)*(?:request|reminder|link|message|invite)\\b"),
    "received" to rx("^\\s+(?:an?\\s+)?(?:new\\s+)?(?:(?:upi|payment|money|collect)\\s+)*(?:request|reminder|link|message|invite)\\b|^\\s+by\\s+(?!you\\b)"),
    "paid" to rx("^\\s+(?:members?|users?|plan|subscription|version)\\b|^\\s+by\\s+(?!(?:you|your|ur|upi|card|debit|credit|net|cash|neft|imps|auto|wallet|sbi|icici|phonepe|google|gpay)\\b)"),
  )
  private val BANK_VERB = rx("\\b(?:debited|credited|withdrawn|deducted|spent|(?:debit|credit)(?=\\s+(?:by|of)\\b))\\b")
  /** "EMI of Rs 2,500 is paid from A/c XX1111" */
  private val FROM_ACCOUNT_VERB = rx("\\b(?:paid|sent|transferred)(?=\\s+from\\s+[^.;]{0,25}?(?:\\ba/c|\\bac\\b|\\bacct\\b|\\baccount\\b))")
  private val INITIATED_FROM_ACCOUNT = rx("\\binitiated\\b$IN_SENTENCE{0,80}\\bfrom\\s+[^.;]{0,25}?(?:\\ba/c|\\bac\\b|\\bacct\\b|\\baccount\\b)")
  /** Only says how long the other side takes: "You sent Rs 500 to X. Usually arrives in 2 min". */
  private val TAKES_TIME = rx("\\b(?:in|within)\\s+\\d+(?:\\s*(?:-|to)\\s*\\d+)?\\s+(?:working\\s+|business\\s+|bank\\s+)?(?:days?|hours?|hrs?|min(?:ute)?s?)\\b")
  private val PAID_OUT = rx("\\b(?:paid|sent)\\s+(?:$TAG\\s+)?to\\b")
  private val YOU_VERB = rx("(?<=\\byou |\\byou've |\\byou have |\\bsuccessfully )(?:paid|sent)\\b|\\b(?:paid|sent)(?=\\s+you\\b)")
  private val VERB_AMOUNT = rx("\\b(?:paid|sent|received|transferred|deposited|refunded|reversed)(?=\\s+(?:(?:of|for|by|with|amount|payment|a|an|refund|successfully|-|:)\\s*)*$TAG)")
  private val AMOUNT_VERB = rx("(?<![a-z0-9])$TAG\\s*(?:/-)?\\s+(?:(?:has|have|been|was|were|is|successfully|payment|amount|only)\\s+)*(paid|sent|received|transferred|deposited|refunded|reversed|added\\s+to)\\b")

  private const val DONE = "(?:successful(?:ly)?|success|completed?|done|confirmed|processed|made|executed)"
  private const val PAY_NOUN = "(?:payment(?!\\s+(?:method|pin|request|reminder|link))|purchase|recharge|top[\\s-]?up|auto[\\s-]?pay)"
  /** "Payment of Rs 45 to X was successful", "AutoPay successful: Rs 149". */
  private val PAYMENT_DONE = rx("\\b$PAY_NOUN\\b$IN_SENTENCE{0,90}?\\b($DONE)\\b|\\b(success(?:ful)?)\\b[!:\\s\\-]*(?:upi\\s+)?$PAY_NOUN\\b|\\bmandate\\b$IN_SENTENCE{0,60}?\\b(executed)\\b")
  private val TRANSFER_DONE = rx("\\b(?:transaction|txn|transfer)\\b$IN_SENTENCE{0,90}?\\b(successful(?:ly)?|success|completed?|done)\\b|\\b(success(?:ful)?)\\b[!:\\s\\-]*(?:upi\\s+)?(?:transaction|txn|transfer)\\b")
  private val TO_SOMEONE = rx("\\b(?:to|at)\\s+(?!(?:your|ur|a/c|ac|acct|account|be|view|see|know|check)\\b)\\S")
  private val FROM_SOMEONE = rx("\\bfrom\\s+(?!(?:your|ur|a/c|ac|acct|account)\\b)(?!$IN_SENTENCE{0,25}\\b(?:bank|balance|wallet|a/c|account)\\b)\\S")
  private val CARD_TXN = rx("\\b(?:txn|transaction|purchase|withdrawal|wdl)\\s+(?:(?:of|for|worth)\\s+)?$TAG$IN_SENTENCE{0,80}\\b(?:card|at|pos|atm|a/c|ac|acct|account)\\b|\\bthank\\s+you\\s+for\\s+using\\s+$IN_SENTENCE{0,40}\\bcard\\b$IN_SENTENCE{0,40}\\bfor\\s+$TAG")

  // ---------- special kinds ----------

  private val REFUND_VERB = rx("\\b(?:refunded|reversed)\\b")
  private const val REFUND_NOUN = "(?:refund(?!\\s+(?:policy|policies|status|request|rules?|terms))|reversal)"
  private val REFUND_ARRIVED = rx(
    "\\b$REFUND_NOUN\\b$IN_SENTENCE{0,110}?\\b(credited|received|deposited|added|successful|completed)\\b|\\b(credited|received|deposited|added)\\b$IN_SENTENCE{0,110}?\\b$REFUND_NOUN\\b",
  )
  private val REFUND_SHORT = rx("$TAG\\s+refund\\s+from\\b|\\brefund\\s+of\\s+$TAG\\s+from\\b")
  private val CREDIT_REVERSED = rx("\\bcredit(?:ed)?\\b(?!\\s+card)[^.;]{0,50}\\b(?:has\\s+been|was|is)\\s+reversed\\b")
  private val CASHBACK = rx("\\bcash\\s?back\\b")
  /** A cashback that came in, group 1..3 = its amount. */
  private val CASHBACK_IN = rx(
    "\\b(?:got|received|earned|won)\\s+(?:a\\s+)?(?:flat\\s+)?$CUR\\s*$NUM\\s+(?:as\\s+)?cash\\s?back" +
      "|(?<![a-z0-9])$CUR\\s*$NUM\\s+(?:as\\s+)?cash\\s?back\\b$IN_SENTENCE{0,60}?\\b(?:credited|received|added|earned)\\b" +
      "|\\bcash\\s?back\\s+(?:of\\s+|worth\\s+|:\\s*)?$CUR\\s*$NUM",
  )
  private val CASHBACK_AMOUNT = rx("$CUR\\s*$NUM\\s+(?:as\\s+)?cash\\s?back|cash\\s?back\\s+(?:of\\s+|worth\\s+|:\\s*)?$CUR\\s*$NUM")
  private val CASHBACK_VERB = rx("\\b(?:got|received|earned|credited|added|deposited)\\b")
  /** "credited to beneficiary ...": my transfer reached the other person. Not income. */
  private val TO_BENEFICIARY = rx(
    "\\bcredited\\s+(?:to|in|into)\\s+(?:the\\s+|your\\s+)?(?:beneficiary|payee|receiver|recipient)\\b|\\bcredited\\s+to\\s+(?:the\\s+)?(?:a/c|acct|account)\\s+of\\b|\\bcredited\\s+to\\b$IN_SENTENCE{0,60}\\bfrom\\s+(?:your|ur)\\b",
  )
  /** "credited to <someone>" with no account, wallet or card of mine named. */
  private val CREDITED_TO_OTHER = rx("\\bcredited\\s+to\\s+(?!(?:your|ur|you|my|a/?c|acct|account)\\b)(?!$IN_SENTENCE{0,60}(?:\\b(?:a/?c|acct|account|wallet|card|bank|balance)\\b|\\bx+\\d{3}))\\S")
  private const val ACCT = "(?:\\ba/c|\\bac\\b|\\bacct\\b|\\baccount\\b)"
  /** Somebody else: "their", "his", "the receiver's", "Ravi Test's", "your friend's". Not "Women's Savings A/c", which is a product. */
  private const val SOMEONE = "(?:(?:their|his|her|(?:the\\s+)?(?:receiver|recipient|payee|beneficiary|other\\s+(?:person|party|side))(?:['’]s)?|(?:your|ur|my)\\s+(?:friend|contact|payee)['’]s)\\b" +
    "|(?:the\\s+)?(?:(?!(?:a/?c|acct|account|from|by|your|ur|my)\\b)[\\p{L}.]+\\s+){0,3}?(?!(?:your|ur|my|(?:wo)?men|child(?:ren)?|kid|student|farmer|citizen|kotak|sbi|hdfc|icici|axis)\\b)[\\p{L}.]+['’]s\\b)"
  /** "credited to their bank account": the other person got my money, whoever the alert is from. */
  private val TO_THEIR_ACCOUNT = rx(
    "\\b(?:credited|deposited|transferred|received|added|sent)\\b(?:(?!\\b(?:your|ur|my|a/c|acct|account)\\b)$IN_SENTENCE){0,60}?\\b(?:to|in|into)\\s+$SOMEONE\\s$IN_SENTENCE{0,25}?$ACCT",
  )
  /** What stands right before "a/c XX2222 credited" when it is theirs, or mine. */
  private val THEIR_BEFORE = rx("(?<![\\p{L}])$SOMEONE\\s[^.;]{0,25}$")
  private val MINE = rx("\\b(?:your|ur|my)\\b[^.;]{0,25}$")

  /** A shop, biller or lender confirming that it got my money. */
  private val SHOP_RECEIPT = rx(
    "\\bpayment\\s+(?:of\\s+$TAG\\s+)?to\\s+$IN_SENTENCE{0,70}\\breceived\\b|\\bwe(?:\\s+have|'ve)?\\s+(?:successfully\\s+)?received\\b|\\breceived\\s+(?:your|ur)\\s+(?:\\w+\\s+)?payment\\b|\\breceived\\b$IN_SENTENCE{0,30}\\bfrom\\s+you\\b" +
      "|\\b(?:payment|emi|premium|amount)\\b$IN_SENTENCE{0,70}\\breceived\\s+(?:for|towards|against)\\b|\\bthank(?:s|\\s+you)\\s+for\\s+(?:your\\s+|the\\s+)?(?:\\w+\\s+)?payment\\b",
  )
  private val INTO_MY_ACCOUNT = rx("\\b(?:in|to|into)\\s+(?:your|ur)\\s+$IN_SENTENCE{0,25}(?:\\ba/c|\\bac\\b|\\bacct\\b|\\baccount\\b)")
  /** My payment reached my credit card: the card side of a card bill, not income. */
  private val CARD_BILL_IN = rx("\\bpayment\\b$IN_SENTENCE{0,80}\\b(?:received|credited)\\b$IN_SENTENCE{0,70}\\bcredit\\s+card\\b|\\breceived\\s+(?:your\\s+)?payment\\b$IN_SENTENCE{0,80}\\bcredit\\s+card\\b")
  private val CARD_BILL_OUT = rx("\\bcredit\\s+card\\s+(?:bill|dues)\\b")
  private val LITE_IN = rx("\\b(?:added|loaded|credited|transferred)\\s+(?:to|in|into)\\s+(?:your\\s+|ur\\s+)?upi\\s*lite\\b|\\bupi\\s*lite\\b$IN_SENTENCE{0,30}\\b(?:top[\\s-]?up|topped\\s+up|load(?:ed)?|recharged)\\b|\\b(?:top[\\s-]?up|topped\\s+up|load(?:ed)?)\\b$IN_SENTENCE{0,40}\\bupi\\s*lite\\b")
  private val LITE_SPENT = rx("\\b(?:using|via|from|through|with|by)\\s+(?:your\\s+)?upi\\s*lite\\b")
  private val LITE_OUT = rx("\\bcredited\\b.*\\bupi\\s*lite\\b.*\\b(?:clos\\w+|deactivat\\w+|disabl\\w+|withdraw\\w*)\\b|\\bupi\\s*lite\\b.*\\b(?:clos\\w+|deactivat\\w+|disabl\\w+|withdraw\\w*)\\b.*\\bcredited\\b")
  private val WALLET_LOAD = rx("\\badded\\s+to\\s+(?:your|ur)\\s+(?:\\w+\\s+){0,2}wallet\\b")

  // ---------- direction ----------

  // "Acct XX222 debited", "A/cX1111 credited", "A/C XXXXX1111 has a credit by". Never "Debit Card" / "Credit Card".
  private val ACCOUNT_THEN_VERB = rx(
    "(?:\\ba/c|\\bac\\b|\\bacct\\b|\\baccount\\b|\\bcard\\b)(?:\\s*(?:no\\.?|number))?\\s*[:.]?\\s*[x*.\\-]*\\s*\\d{2,}[^.;]{0,25}?\\b(debited|credited|(?:debit|credit)(?!\\s*(?:card|limit)))\\b",
  )
  // "debited from your A/c", "credited to A/c", "Received Rs.2000.00 in your Kotak Bank AC"
  private val VERB_THEN_ACCOUNT = rx(
    "\\b(debited|credited|deposited|withdrawn|transferred|received|sent|spent)\\b[^.;]{0,45}?\\b(from|to|in|into|on)\\s+(your\\s+|ur\\s+)?[^.;]{0,25}?(?:\\ba/c|\\bac\\b|\\bacct\\b|\\baccount\\b|\\bcard\\b)",
  )
  private val FROM_MY_ACCOUNT = rx("\\bfrom\\s+(?:your|ur)\\s+[^.;]{0,25}?(?:\\ba/c|\\bac\\b|\\bacct\\b|\\baccount\\b)")
  private val TO_YOU = rx("\\b(?:paid|sent)\\s+(?:$TAG\\s+)?(?:to\\s+)?you\\b")
  private val APP_DEBIT = rx("\\b(?:paid|sent)\\s+(?:$TAG\\s+)?to\\b|(?<=\\byou )(?:paid|sent)\\b")
  private val CREDIT_PHRASES = rx("\\b(?:received|credited|deposited|added\\s+to)\\b")
  private val DEBIT_PHRASES = rx(
    "\\b(?:debited|spent|sent|paid|withdrawn|deducted|purchased|transferred\\s+to|debit\\s+(?:of|by)|(?:withdrawal|wdl)\\s+(?:of|at))\\b",
  )
  private val DEBIT_EVENT = rx("\\b(?:debited|spent|deducted|withdrawn)\\b|(?<=\\byou |\\byou've )(?:paid|sent)\\b|\\b(?:paid|sent)(?=\\s+$TAG)")

  private val ACCOUNT = rx(
    "(?:\\ba/c|\\bac\\b|\\bacc\\b|\\bacct\\b|\\baccount\\b|\\bcard\\b)(?:\\s*(?:no\\.?|number|ending(?:\\s*(?:with|in))?))?\\s*[:.]?\\s*(?:[x*.\\-]+\\s*)?(\\d{3,})",
  )
  /** "transferred to A/c XX2222 from your A/c XX1111": the second one is mine. */
  private val TO_OTHER_FROM_MINE = rx("\\bto\\s+(?:a/c|acct|account)\\b[^.;]{0,40}?\\bfrom\\s+(?:your|ur)\\s+[^.;]{0,25}?(?:a/c|acct|account)\\s*(?:no\\.?\\s*)?[x*]*(\\d{3,})")
  private val CARD_ENDING = rx("\\bending\\s*(?:with|in)?\\s*[x*]*(\\d{3,4})\\b")

  // ---------- references ----------

  private val ANY_VPA = Regex("[\\w.\\-]+@[\\w.\\-]+")
  private const val SEP = "[\\s:.#/\\-]*(?:is\\b[\\s:]*)?"
  /** NEFT / RTGS UTR: bank code + letters/digits, 14 to 22 long ("SBINH26355123456"). An IFSC (11 long) doesn't fit. */
  private const val ALNUM_UTR = "[a-z]{4}(?=[a-z0-9]{10,18}\\b)[a-z0-9]{0,3}\\d{8,18}"
  /** Strongest label first: only bank references. "UPI transaction ID" is the bank's ref; a plain "Transaction ID" is not. */
  private val REF_PATTERNS = listOf(
    rx("\\b(?:utr|rrn)\\b\\.?\\s*(?:no|number|num|id)?\\b$SEP(\\d{10,16}|$ALNUM_UTR)\\b"),
    rx("\\b(?:upi|imps)/(?:[a-z0-9]{2,4}/)?(\\d{12})\\b"),
    rx("\\b(?:neft|rtgs)/(?:[a-z0-9]{2,4}/)?(\\d{10,16}|$ALNUM_UTR)\\b"),
    rx("\\bupi\\s*(?:transaction|txn|trans?)\\.?\\s*(?:ref(?:erence)?\\.?\\s*)?(?:id|no|number)?\\b$SEP(\\d{10,16})\\b"),
    rx("\\b(?:upi|imps|neft|rtgs)\\s*ref(?:erence)?\\.?\\s*(?:no|number|num|id)?\\b$SEP(\\d{10,16}|$ALNUM_UTR)\\b"),
    rx("\\b(?:upi|imps)\\b$SEP(\\d{12})\\b"),
    rx("\\bref(?:erence)?\\.?\\s*(?:no|number|num|id)?(?![a-z])$SEP(\\d{10,16}|$ALNUM_UTR)\\b"),
    rx("\\b(?:neft|rtgs)\\b$SEP($ALNUM_UTR)\\b"),
  )
  /** "mandate ref no", "order ref": a number that is not about this one payment at the bank. */
  private val OTHER_REF = rx("\\b(?:mandate|umn|umrn|e-?nach|nach|si|autopay|registration|order|booking|complaint|ticket|request|service|customer|policy|loan|application|invoice|bill|folio|consumer|dispute)\\s*(?:upi\\s*)?$")
  private val APP_TXN = rx("\\b(?:transaction|txn)\\.?\\s*(?:id|no|number)\\b$SEP([a-z0-9][a-z0-9_\\-]{7,49})")

  // ---------- date in the message ----------

  private const val MONTHS = "jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec"
  /** 0: day, month name, year? · 1: day, month (either group), year · 2: year, month, day */
  private val DATES = listOf(
    rx("(?<![a-z0-9/\\-])(\\d{1,2})[\\s\\-/]?($MONTHS)[a-z]{0,6}(?:[\\s\\-/,']{0,2}(\\d{4}|\\d{2}))?(?![\\d/])"),
    rx("(?<![a-z0-9/\\-])(\\d{1,2})(?:/(\\d{1,2})/|-(\\d{1,2})-)(\\d{4}|\\d{2})(?![\\d/\\-])"),
    rx("(?<![a-z0-9/\\-])(20\\d{2})-(\\d{1,2})-(\\d{1,2})(?![\\d/\\-])"),
  )
  /** Dates that are not the payment's own date. */
  private val OTHER_DATE = rx("\\b(?:due|till|until|before|next|scheduled|expir\\w+|valid|from|by|(?:txn|transaction|order|purchase|payment|bill|invoice|mandate|cheque|chq)\\s+(?:dated|of))\\b[\\s:]*(?:on\\s+|date\\s+|is\\s+|was\\s+)*$")
  private const val DAY_MS = 24 * 3600_000L

  /** "Rs.45.00 Dr. from A/C X1111 and Cr. to name@bank" */
  private val DR_CR = rx("(?<=\\d\\s)dr\\.?(?=\\s+from\\b)|(?<=\\d\\s)cr\\.?(?=\\s+to\\b)|(?<=\\band )cr\\.?(?=\\s+to\\b)")

  /** What was read before the last checks. */
  private class Kind(val type: TxType, val role: String? = null, val who: String? = null)

  fun classify(text: String, sender: String?, source: String, time: Long): ParseResult {
    val norm = normalize(text)
    if (norm.isEmpty()) return ParseResult.NotMoney
    val core = maskName(norm, DR_CR.replace(CONDITION.replace(norm, " ").ifBlank { norm }) { if (it.value.startsWith("d", ignoreCase = true)) "debited" else "credited" })

    val money = looksMoney(norm)
    /** Not sure: the review list decides. Nothing about money: dropped as before. */
    fun unclear() = if (money || FOREIGN.containsMatchIn(norm)) ParseResult.Unrecognized else ParseResult.NotMoney

    val failed = FAILED.containsMatchIn(core)
    fun ev(rx: Regex) = pastMatches(core, rx, failed)
    val past = ev(PAST_VERB).isNotEmpty()
    val bankVerb = ev(BANK_VERB).isNotEmpty()
    val strong = bankVerb || ev(YOU_VERB).isNotEmpty() || ev(VERB_AMOUNT).isNotEmpty() || ev(AMOUNT_VERB).isNotEmpty() ||
      ev(FROM_ACCOUNT_VERB).isNotEmpty()
    val success = doneMatch(core, PAYMENT_DONE) || doneMatch(core, TRANSFER_DONE)
    val done = strong || success
    val pending = PENDING.containsMatchIn(if (strong && ev(PAID_OUT).isNotEmpty()) TAKES_TIME.replace(core, " ") else core)
    val future = FUTURE.containsMatchIn(core)

    if (OTP.containsMatchIn(norm) && (OTP_DELIVERY.containsMatchIn(norm) || !done)) return ParseResult.Ignored("otp")
    if (REQUEST.containsMatchIn(core) && !strong) return if (past || success || REQUEST_PAID.containsMatchIn(core)) unclear() else ParseResult.Ignored("request")

    val refund = isRefund(core, failed)
    if (failed && !refund) return if (done) unclear() else ParseResult.Ignored("failed")
    if (BLOCKED.containsMatchIn(core) && !strong) return ParseResult.Ignored("blocked")
    if (pending && !bankVerb) return if (done || INITIATED_FROM_ACCOUNT.containsMatchIn(core)) unclear() else ParseResult.Ignored("pending")
    if (MANDATE_SETUP.containsMatchIn(core) && !strong) return ParseResult.Ignored("mandate")

    val cashback = cashbackIn(core, future && !bankVerb)
    val cardTxn = CARD_TXN.containsMatchIn(core)
    if (future && !done) return if (past || cardTxn) unclear() else ParseResult.Ignored("future")
    if (LIMIT.containsMatchIn(core) && !done && !cardTxn) return ParseResult.Ignored("limit")
    if (PROMO.containsMatchIn(core) && !done && cashback == null) return if (past || (cardTxn && ACCOUNT.containsMatchIn(core))) unclear() else ParseResult.Ignored("promo")
    if (SUMMARY.containsMatchIn(core) && ACCOUNT.find(core) == null) return unclear()
    if (CREDIT_REVERSED.containsMatchIn(core)) return unclear()

    val ref = findRef(norm)
    val kind = findKind(core, norm, refund, cashback != null, failed, ref)
    if (kind == null) {
      // The cut "when / if ..." part held the payment itself ("When you used your card, Rs 45 was debited").
      if (!past && pastMatches(IF_PART.replace(norm, " "), BANK_VERB, failed).isNotEmpty()) return unclear()
      if (BALANCE_ONLY.containsMatchIn(norm) && !past && otherAmounts(core, BALANCE.findAll(core).map { it.groups[1]!!.range }.toList()).isEmpty()) return ParseResult.Ignored("balance")
      // "Payment to X was successful" with no amount at all still has to be seen.
      return if (past || success) unclearPayment(core, money, failed) else unclear()
    }

    val unknown = source == Sources.SMS && !Banks.isKnownSender(sender)
    if (unknown && kind.type != TxType.DEBIT && BAIT.containsMatchIn(core)) return unclear()

    val amount = (if (kind.role == Roles.CASHBACK && cashback != null) cashback else pickAmount(core, kind.type))
      ?: return unclearPayment(core, money, failed)
    if (amount <= 0L) return ParseResult.Unrecognized

    val lower = core.lowercase()
    var role = kind.role
    if (role == null && kind.type == TxType.CREDIT && CASHBACK.containsMatchIn(lower)) role = Roles.CASHBACK
    if (role == null && kind.type == TxType.DEBIT && ATM_WORD.containsMatchIn(lower) && CASH_WORD.containsMatchIn(lower)) role = Roles.CASH
    if (role == null && kind.type == TxType.DEBIT && CARD_BILL_OUT.containsMatchIn(lower)) role = Roles.SELF_TRANSFER
    if (role == null && kind.type == TxType.CREDIT && WALLET_LOAD.containsMatchIn(lower)) role = Roles.SELF_TRANSFER
    if (kind.type == TxType.REFUND) role = Roles.REFUND

    val merchant = kind.who ?: findMerchant(norm, kind.type)
    val finalMerchant = when {
      role == Roles.CASH && (merchant == null || Regex("\\bATM\\b", IC).containsMatchIn(merchant)) -> "ATM cash"
      else -> merchant
    }

    return ParseResult.Tx(
      ParsedTx(
        type = kind.type,
        amountPaise = amount,
        merchantOrPerson = finalMerchant,
        accountLast4 = findAccount(norm, namesTheirAccount(core)),
        upiRef = ref,
        balanceAfterPaise = BALANCE.find(norm)?.groups?.get(1)?.value?.let { toPaise(it) },
        rawText = text,
        source = source,
        sender = sender,
        time = time,
        suggestedRole = role,
        refKind = if (ref != null) "UTR" else null,
        appTxnId = findAppTxnId(norm, ref),
        msgDate = findDate(norm, time),
        unknownSender = unknown,
      ),
    )
  }

  /**
   * Shop names can hold words the checks below look for ("at PENDING SINGH", "to Blocked Shoes"). Such a name is
   * replaced before deciding, or a real payment would be dropped. Only when the word is written as part of a name:
   * capital first letter and another capitalised word behind it. Failure words must also start the name.
   */
  private val NAME_TRAP = Regex(
    "^(?i:failed|declined|rejected|insufficient|refund|not|never|be|get|your)\\s+\\p{Lu}" +
      "|(?:^|\\s)(?i:pending|processing|initiated|awaiting|on\\s+(?:the|its)\\s+way|blocked|scheduled|upcoming|reminder|statement|request|limit|this\\s+(?:week|month|year)|last\\s+(?:week|month|year)|loan|offers?|win|voucher|discount|coupon|confirm|verify)(?=\\s+\\p{Lu}|$)",
  )
  private val TRAP_TAIL = Regex("(?:^|\\s)(?i:pending|processing|initiated|awaiting|on\\s+(?:the|its)\\s+way|blocked|scheduled|request)$")

  private fun maskName(norm: String, core: String): String {
    var out = core
    for (t in listOf(TxType.DEBIT, TxType.CREDIT)) {
      val who = findMerchant(norm, t) ?: continue
      val trap = NAME_TRAP.find(who) ?: continue
      if (!trap.value.trim()[0].isUpperCase() || TRAP_TAIL.containsMatchIn(who)) continue
      out = out.replace(Regex("(?<![\\p{L}\\d])" + Regex.escape(who) + "(?![\\p{L}\\d])"), "Somebody")
    }
    return out
  }

  private val ATM_WORD = rx("\\batm\\b|\\bwdl\\b|withdrawn|withdrawal|cash\\s+withdraw")
  private val CASH_WORD = rx("\\batm\\b|\\bcash\\b|\\bwdl\\b")

  /** A completed payment whose amount can't be read must reach the review list even without "Rs". */
  private fun unclearPayment(core: String, money: Boolean, failed: Boolean): ParseResult =
    if (money || FOREIGN.containsMatchIn(core) || LONG_AMOUNT.containsMatchIn(core) || doneMatch(core, PAYMENT_DONE) ||
      ACCOUNT_THEN_VERB.findAll(core).any { !isNotPast(core, it.groups[1]!!.range, failed) }
    ) ParseResult.Unrecognized else ParseResult.NotMoney

  /** Direction and special kind, or null when it isn't clear. */
  private fun findKind(core: String, norm: String, refund: Boolean, cashback: Boolean, failed: Boolean, ref: String?): Kind? {
    val debited = pastMatches(core, Regex("\\bdebited\\b", IC), failed).isNotEmpty()
    val past = pastMatches(core, PAST_VERB, failed).isNotEmpty()

    if (LITE_IN.containsMatchIn(core) && !LITE_SPENT.containsMatchIn(core) && (past || doneMatch(core, PAYMENT_DONE) || doneMatch(core, TRANSFER_DONE) || LITE_LOADED.containsMatchIn(core))) {
      // Money left the bank account for his own wallet. DEBIT on both sides, so the bank SMS and the app alert can pair up.
      return Kind(TxType.DEBIT, Roles.SELF_TRANSFER, "UPI Lite")
    }
    if (LITE_OUT.containsMatchIn(core) && !debited) return Kind(TxType.CREDIT, Roles.SELF_TRANSFER, "UPI Lite")
    if (CARD_BILL_IN.containsMatchIn(core) && !debited && !refund && !cashback) return Kind(TxType.CREDIT, Roles.SELF_TRANSFER)
    if (SHOP_RECEIPT.containsMatchIn(core) && !debited && !refund && !INTO_MY_ACCOUNT.containsMatchIn(core)) return null
    if (!debited && !refund && TO_BENEFICIARY.containsMatchIn(core)) {
      // The bank's second message about a transfer. Without a ref it can't be tied to the first one: let him decide.
      if (ref != null) return Kind(TxType.DEBIT, null, first(norm, BENEFICIARY))
      // "₹45 sent to Ravi. Credited to the receiver's account": the alert about the payment itself
      val sent = sentAt(core, failed) ?: return null
      val reached = TO_BENEFICIARY.find(core)!!.range.first
      return if (sent < reached && SENTENCE_END.containsMatchIn(core.substring(sent, reached))) Kind(TxType.DEBIT) else null
    }
    if (refund) return Kind(TxType.REFUND)
    if (cashback) return Kind(TxType.CREDIT, Roles.CASHBACK)
    return detectType(core, failed)?.let { Kind(it) }
  }

  private val LITE_LOADED = rx("\\b(?:loaded|topped\\s+up|recharged)\\b")

  private fun isRefund(core: String, failed: Boolean): Boolean {
    if (pastMatches(core, REFUND_VERB, failed).isNotEmpty()) return true
    for (m in REFUND_ARRIVED.findAll(core)) {
      val g = m.groups[1] ?: m.groups[2]!!
      if (!isNotPast(core, g.range, failed)) return !myDebitFirst(core, m.range.first, failed)
    }
    return REFUND_SHORT.containsMatchIn(core) && !PENDING.containsMatchIn(core) && !FUTURE.containsMatchIn(core) &&
      pastMatches(core, DEBIT_EVENT, failed).isEmpty()
  }

  private fun myDebitFirst(core: String, at: Int, failed: Boolean) =
    pastMatches(core, DEBIT_EVENT, failed).any { it.range.first < at }

  /** Amount of a cashback that really came in, when that is what the message is about. */
  private fun cashbackIn(core: String, notYet: Boolean): Long? {
    if (notYet) return null
    val m = CASHBACK_IN.find(core) ?: return null
    if (pastMatches(core, CASHBACK_VERB, false).isEmpty()) return null
    if (myDebitFirst(core, m.range.first, false)) return null
    val num = m.groups.drop(1).firstNotNullOfOrNull { it } ?: return null
    if (SCALE.containsMatchIn(core.substring(num.range.last + 1))) return null
    return toPaise(num.value)
  }

  fun normalize(text: String): String =
    text.replace('\u00A0', ' ').replace('\u202F', ' ').replace(Regex("[\\r\\n\\t]+"), " ")
      .replace(Regex("\\s{2,}"), " ").trim()

  /** True if the text contains an amount: Rs/INR/₹ amount, or "debited by 45.00" style. */
  fun looksMoney(text: String): Boolean {
    val norm = normalize(text)
    return ANY_CUR.containsMatchIn(norm) || AMOUNT_CUR.containsMatchIn(norm) ||
      PHRASE_AMOUNT.findAll(norm).any { untaggedOk(norm, it) } ||
      GENERIC_BY_DECIMAL.containsMatchIn(norm) || LONG_AMOUNT.containsMatchIn(norm)
  }
  private val ANY_CUR = rx("(?<![a-z0-9])$CUR\\s*[:.]?\\s*\\d")

  private fun pastMatches(core: String, rx: Regex, failed: Boolean): List<MatchResult> =
    rx.findAll(core).filter { !isNotPast(core, (it.groups.drop(1).firstNotNullOfOrNull { g -> g } ?: it.groups[0]!!).range, failed) }.toList()

  /** True when the verb at [r] is about something that hasn't happened ("will be", "not", "any amount", "request sent"). */
  private fun isNotPast(core: String, r: IntRange, failed: Boolean): Boolean {
    if (NOT_PAST_BEFORE.containsMatchIn(core.substring(maxOf(0, r.first - 45), r.first))) return true
    val after = core.substring(r.last + 1, minOf(core.length, r.last + 101))
    if (NOT_PAST_AFTER.containsMatchIn(after)) return true
    if (failed && WILL_COME_BACK.containsMatchIn(after)) return true
    return NOT_MONEY_AFTER[core.substring(r).lowercase()]?.containsMatchIn(after) == true
  }

  private fun doneMatch(core: String, rx: Regex): Boolean = rx.findAll(core).any { m ->
    val g = m.groups.drop(1).firstNotNullOfOrNull { it }!!
    !NOT_PAST_BEFORE.containsMatchIn(core.substring(maxOf(0, g.range.first - 45), g.range.first))
  }

  private val SENTENCE_END = Regex("[.;!]\\s")
  private val TO_ME = rx("\\bto\\s+(?:you|your|ur|me|my)\\b")
  private val YOU_BEFORE = rx("\\byou(?:['’]ve|\\s+have)?\\s+(?:successfully\\s+)?$")

  /** Where the message says money was paid or sent to somebody who isn't me, or null. */
  private fun sentAt(core: String, failed: Boolean): Int? =
    APP_DEBIT.findAll(core).firstOrNull { m ->
      !isNotPast(core, IntRange(m.range.first, m.range.first + 3), failed) && !TO_ME.containsMatchIn(m.value + core.substring(m.range.last + 1).take(6))
    }?.range?.first

  /**
   * "₹45 sent to Ravi. Credited to a/c XX2222", where the account at [at] got the money: whose is it?
   * Null when the message doesn't say. Then it is asked about, not guessed.
   */
  private fun creditAfterSending(core: String, at: Int, mine: Boolean, failed: Boolean): TxType? {
    val sent = sentAt(core, failed)?.takeIf { it < at } ?: return TxType.CREDIT
    val iSent = YOU_BEFORE.containsMatchIn(core.substring(0, sent)) || FROM_MY_ACCOUNT.containsMatchIn(core)
    return if (mine == iSent) null else if (iSent) TxType.DEBIT else TxType.CREDIT
  }

  /** The account that got the money in a message about money I sent: not mine, so it says nothing about which payment this is. */
  private fun namesTheirAccount(core: String): Boolean {
    if (TO_BENEFICIARY.containsMatchIn(core) || TO_THEIR_ACCOUNT.containsMatchIn(core)) return true
    val sent = sentAt(core, false)
    fun theirs(at: Int, mine: Boolean) = !mine && sent != null && sent < at
    return ACCOUNT_THEN_VERB.findAll(core).any {
      val before = core.substring(0, it.range.first)
      it.groupValues[1].startsWith("credit", ignoreCase = true) && (THEIR_BEFORE.containsMatchIn(before) || theirs(it.range.first, MINE.containsMatchIn(before)))
    } || VERB_THEN_ACCOUNT.findAll(core).any {
      it.groupValues[1].lowercase() in GOT && !it.groupValues[2].equals("from", ignoreCase = true) && theirs(it.range.first, MY_WORD.containsMatchIn(it.value))
    }
  }
  private val GOT = setOf("credited", "deposited", "received", "transferred")
  private val MY_WORD = rx("\\b(?:your|ur|my)\\b")

  private fun detectType(core: String, failed: Boolean): TxType? {
    // 1) Verb attached right after my account: "Acct XX222 debited", "A/c X1111 credited by"
    val candidates = mutableListOf<Pair<Int, TxType?>>()
    ACCOUNT_THEN_VERB.findAll(core).firstOrNull { m ->
      !isNotPast(core, m.groups[1]!!.range, failed) &&
        !(m.groupValues[1].startsWith("credit", ignoreCase = true) && THEIR_BEFORE.containsMatchIn(core.substring(0, m.range.first)))
    }?.let { m ->
      candidates.add(
        m.range.first to if (m.groupValues[1].startsWith("debit", ignoreCase = true)) TxType.DEBIT
        else creditAfterSending(core, m.range.first, MINE.containsMatchIn(core.substring(0, m.range.first)), failed),
      )
    }
    // 2) Verb then my account: "credited to your A/c", "Sent Rs.250 From HDFC Bank A/C"
    VERB_THEN_ACCOUNT.findAll(core).firstOrNull { !isNotPast(core, it.groups[1]!!.range, failed) && !TO_THEIR_ACCOUNT.matchesAt(core, it.range.first) }?.let { m ->
      val v = m.groupValues[1].lowercase()
      val prep = m.groupValues[2].lowercase()
      // "sent to Your Store from A/c X1111": the account belongs to "from", not to "your"
      val mine = m.groupValues[3].isNotEmpty() && !Regex("\\bfrom\\b", IC).containsMatchIn(m.value.substring(m.groups[3]!!.range.last + 1 - m.range.first))
      val youSent = Regex("\\byou(?:'ve|\\s+have)?\\s+(?:successfully\\s+)?$", IC).containsMatchIn(core.substring(0, m.range.first))
      val t = when (v) {
        "debited", "withdrawn", "spent" -> TxType.DEBIT
        "sent" -> if (prep != "from" && mine && !youSent) TxType.CREDIT else TxType.DEBIT
        "credited", "deposited", "received" -> TxType.CREDIT
        // transferred: "to A/c XX2222 from your A/c XX1111" left my account
        else -> if (prep == "from" || (!mine && FROM_MY_ACCOUNT.containsMatchIn(core))) TxType.DEBIT else TxType.CREDIT
      }
      candidates.add(m.range.first to if (t == TxType.CREDIT && v in GOT) creditAfterSending(core, m.range.first, MY_WORD.containsMatchIn(m.value), failed) else t)
    }
    if (candidates.isNotEmpty()) return candidates.minByOrNull { it.first }!!.second

    // 3) App notification style
    if (pastMatches(core, TO_YOU, failed).isNotEmpty()) return TxType.CREDIT
    if (APP_DEBIT.findAll(core).any { !isNotPast(core, IntRange(it.range.first, it.range.first + 3), failed) }) return TxType.DEBIT

    // 4) Earliest past debit vs credit keyword
    val debit = pastMatches(core, DEBIT_PHRASES, failed).firstOrNull()?.range?.first
    val credit = pastMatches(core, CREDIT_PHRASES, failed).firstOrNull { !CREDITED_TO_OTHER.matchesAt(core, it.range.first) && !TO_THEIR_ACCOUNT.matchesAt(core, it.range.first) }?.range?.first
    if (credit != null || debit != null) {
      return if (debit == null || (credit != null && credit < debit)) TxType.CREDIT else TxType.DEBIT
    }

    // 5) No verb, but a payment that is said to be done
    val to = TO_SOMEONE.containsMatchIn(core)
    val from = FROM_SOMEONE.containsMatchIn(core)
    if (CREDIT_PHRASES.containsMatchIn(core)) return null
    if (doneMatch(core, PAYMENT_DONE)) return if (from && !to) null else TxType.DEBIT
    if (doneMatch(core, TRANSFER_DONE)) return if (to) TxType.DEBIT else null
    if (CARD_TXN.containsMatchIn(core) && !SUSPICIOUS.containsMatchIn(core)) return TxType.DEBIT
    return null
  }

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

  /** "debited by 60" is money; "received 2 items" is not. */
  private fun untaggedOk(text: String, m: MatchResult): Boolean {
    val num = m.groupValues[2]
    if (!amountLooksValid(num, tagged = false)) return false
    if (num.contains('.') || num.contains(',')) return true
    if (m.groupValues[1].lowercase() in setOf("debited", "credited", "withdrawn", "deducted", "adjusted")) return true
    return Regex("^\\s+to\\b", IC).containsMatchIn(text.substring(m.range.last + 1))
  }

  private fun overlaps(r: IntRange, spans: List<IntRange>) = spans.any { it.first <= r.last && r.first <= it.last }

  private const val LINK = "(?:(?:by|for|of|with|amount|amt|a|an|transfer|neft|imps|upi|has|have|been|is|was|successfully|payment|you|only)\\b[\\s:.\\-]*)*"
  private fun verbBefore(v: String) = rx("\\b(?:$v)\\b[\\s:.\\-]*$LINK$")
  private fun verbAfter(v: String) = rx("^(?:/-)?\\s*$LINK(?:$v)\\b")
  private val BANK_NEAR = mapOf(
    TxType.DEBIT to "debited|debit|withdrawn|deducted|spent", TxType.CREDIT to "credited|credit|deposited",
    TxType.REFUND to "refunded|reversed|refund|reversal|credited",
  ).mapValues { verbBefore(it.value) to verbAfter(it.value) }
  private val APP_NEAR = mapOf(
    TxType.DEBIT to "paid|sent|transferred|payment|purchase|withdrawal|wdl|transaction|txn", TxType.CREDIT to "received|added|paid|sent|transferred",
    TxType.REFUND to "received|added|deposited",
  ).mapValues { verbBefore(it.value) to verbAfter(it.value) }

  /** Rs / INR / ₹ amounts (whole match, number) outside [skip], in reading order. */
  private fun otherAmounts(core: String, skip: List<IntRange>): List<Pair<IntRange, MatchGroup>> =
    (CUR_AMOUNT.findAll(core) + AMOUNT_CUR.findAll(core)).map { it.range to it.groups[1]!! }
      .filter { !overlaps(it.second.range, skip) && amountLooksValid(it.second.value, tagged = true) }
      .sortedBy { it.first.first }
      .toList()

  /** The amount next to the verb. If several different amounts are left and none is next to it: null, never a guess. */
  private fun pickAmount(core: String, type: TxType): Long? {
    val skip = BALANCE.findAll(core).map { it.groups[1]!!.range }.toList() +
      (if (type == TxType.DEBIT) CASHBACK_AMOUNT.findAll(core).map { m -> m.groups.drop(1).firstNotNullOf { it }.range }.toList() else emptyList())
    val tagged = otherAmounts(core, skip)
    if (tagged.isNotEmpty()) {
      fun near(rxs: Pair<Regex, Regex>) = tagged.firstOrNull { (whole, _) ->
        rxs.first.containsMatchIn(core.substring(maxOf(0, whole.first - 60), whole.first)) ||
          rxs.second.containsMatchIn(core.substring(whole.last + 1))
      }
      val pick = near(BANK_NEAR[type]!!) ?: near(APP_NEAR[type]!!)
        ?: tagged.first().takeIf { tagged.map { t -> toPaise(t.second.value) }.distinct().size == 1 } ?: return null
      if (SCALE.containsMatchIn(core.substring(pick.second.range.last + 1))) return null
      return toPaise(pick.second.value)
    }
    // A currency amount that can't be read ("Rs 1.525") must not fall through to some other number.
    if (ANY_CUR.findAll(core).any { c -> skip.none { it.first <= c.range.last } }) return null
    return PHRASE_AMOUNT.findAll(core)
      .firstOrNull { !overlaps(it.groups[2]!!.range, skip) && untaggedOk(core, it) }
      ?.takeIf { !SCALE.containsMatchIn(core.substring(it.groups[2]!!.range.last + 1)) }
      ?.let { toPaise(it.groupValues[2]) }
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

  private fun findAccount(norm: String, beneficiary: Boolean): String? {
    if (beneficiary) {
      // Two accounts may be named: only the one that is debited, or called "from ..." / "from your ...", is mine.
      return ACCOUNT.findAll(norm).firstOrNull { m ->
        Regex("\\bfrom\\s+(?:(?:your|ur)\\b[^.;]{0,25})?$", IC).containsMatchIn(norm.substring(0, m.range.first)) ||
          Regex("^[^.;]{0,25}?\\bdebited\\b", IC).containsMatchIn(norm.substring(m.range.last + 1))
      }?.groupValues?.get(1)?.takeLast(4)
    }
    TO_OTHER_FROM_MINE.find(norm)?.let { return it.groupValues[1].takeLast(4) }
    CARD_ENDING.find(norm)?.let { return it.groupValues[1].takeLast(4) }
    for (m in ACCOUNT.findAll(norm)) {
      val d = m.groupValues[1]
      if (d.length > 18) continue
      return d.takeLast(4)
    }
    return null
  }

  /**
   * The bank ref number in a message whose kind he told Paishe himself (one message, or a whole format).
   * Nothing else in it was understood, so with two different refs it is null: never a guess.
   */
  fun refIn(text: String): String? = findRefs(normalize(text)).distinctBy { Refs.key(it) }.singleOrNull()

  /** My account in such a message. */
  fun accountIn(text: String): String? = normalize(text).let { findAccount(it, namesTheirAccount(it)) }

  private fun findRef(norm: String): String? = findRefs(norm).firstOrNull()

  /** Bank references only, the surest first. Phone numbers in UPI IDs, mandate / order refs and app transaction ids are never returned. */
  private fun findRefs(norm: String): Sequence<String> {
    val t = ANY_VPA.replace(norm, " @ ")
    return REF_PATTERNS.asSequence().flatMap { it.findAll(t) }
      .filter { m -> !OTHER_REF.containsMatchIn(t.substring(maxOf(0, m.range.first - 30), m.range.first)) }
      .map { it.groupValues[1].uppercase() }
  }

  private fun findAppTxnId(norm: String, ref: String?): String? {
    for (m in APP_TXN.findAll(norm)) {
      val v = m.groupValues[1].trimEnd('-', '_')
      if (v.length < 8 || v.none { it.isDigit() } || v.uppercase() == ref) continue
      return v
    }
    return null
  }

  /** The payment's date as printed. Only dates from 31 days before the message up to the next day are believed. */
  private fun findDate(norm: String, time: Long): Long? {
    val found = mutableListOf<Triple<Int, Boolean, Long>>()
    for ((kind, rx) in DATES.withIndex()) for (m in rx.findAll(norm)) {
      val before = norm.substring(maxOf(0, m.range.first - 35), m.range.first)
      if (OTHER_DATE.containsMatchIn(before)) continue
      fun g(n: Int) = m.groups[n]?.value
      val day = g(if (kind == 2) 3 else 1)!!.toInt()
      val month = when (kind) {
        0 -> MONTHS.split('|').indexOf(g(2)!!.lowercase())
        1 -> (g(2) ?: g(3))!!.toInt() - 1
        else -> g(2)!!.toInt() - 1
      }
      val year = g(when (kind) { 0 -> 3; 1 -> 4; else -> 1 })
      val cal = Calendar.getInstance()
      cal.timeInMillis = time
      val years = year?.let { listOf(if (it.length == 2) 2000 + it.toInt() else it.toInt()) }
        ?: listOf(cal.get(Calendar.YEAR), cal.get(Calendar.YEAR) - 1, cal.get(Calendar.YEAR) + 1)
      for (y in years) {
        val at = try {
          Calendar.getInstance().apply { isLenient = false; clear(); set(y, month, day) }.timeInMillis
        } catch (e: IllegalArgumentException) {
          continue
        }
        if (at > time + DAY_MS || at < time - 31 * DAY_MS) continue
        found.add(Triple(m.range.first, ON_BEFORE.containsMatchIn(before), at))
        break
      }
    }
    return found.sortedWith(compareBy({ !it.second }, { it.first })).firstOrNull()?.third
  }
  private val ON_BEFORE = rx("\\b(?:on|date|dated|dt)[\\s:.]*$")

  // ---------- merchant / person ----------

  private val STOP_WORDS = setOf(
    "your", "you", "your a/c", "a/c", "ac", "acct", "account", "upi", "neft", "imps", "rtgs", "mob bk", "mobile banking",
    "transfer", "bank", "the", "atm", "pos", "net banking", "ecom", "card", "self", "rs", "inr",
  )

  private val NUMBER_NOT_NAME = rx("^\\d+[\\s-]?(?:(?:$MONTHS)[a-z]*|days?|hours?|hrs|mins?|minutes|points?|items?|times?|working|business)\\b")

  private fun clean(raw: String?): String? {
    if (raw == null) return null
    var s = raw.trim().trim('.', ',', ';', ':', '-', '(', ')', '/', '*', ' ')
    s = s.replace(Regex("\\s{2,}"), " ")
    if (s.length < 2) return null
    val low = s.lowercase()
    if (low in STOP_WORDS) return null
    if (Regex("(?:\\brs[.:]?|\\binr:?|₹)\\s*\\d", IC).containsMatchIn(s)) return null
    if (Regex("^(?:neft|imps|upi|rtgs|nach|ach)\\b", IC).containsMatchIn(s)) return null
    if (Regex("^(?:your|ur|a/c|ac\\b|acct|account|card|reversal\\b|refund\\b|upi/|imps/|neft/|vpa\\b)", IC).containsMatchIn(s)) return null
    // "99 Pancakes" is a shop; "21 Dec", "10 days", "1800 ..." are not
    if (s[0].isDigit() && (!Regex("^\\d{1,3}[\\s-]?[A-Za-z]{3,}").containsMatchIn(s) || NUMBER_NOT_NAME.containsMatchIn(s))) return null
    if (Regex("\\b(?:a/c|acct|account)\\b|\\bcard\\s+(?:no\\.?\\s*)?[x*]*\\d{3,}", IC).containsMatchIn(s)) return null
    if (Regex("^dispute\\b", IC).containsMatchIn(s)) return null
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

  /** Where a name stops. "on" only before a date or "your ..." ("Cafe On Wheels"); a dot after an initial or title doesn't stop it. */
  private const val INITIAL = "(?<!\\b(?:[a-z]|dr|mr|mrs|ms|st|sr|jr|shri|smt|prof|pvt))"
  private const val END = "(?=\\s+(?:via|ref|refno|rrn|utr|upi|thru|from|has|is|was|were|using|not|avl|avbl|bal|info|dated|txn|successful|successfully|completed|executed|failed|debited|credited|if|towards|within)\\b" +
    "|\\s+transaction\\s+(?:id|no|number)\\b|\\s+on\\s+(?:\\d|(?:date|dt|your|ur|a/c|card|upi|google|phonepe|whatsapp|mon|tue|wed|thu|fri|sat|sun|$MONTHS)\\b)|\\s+at\\s+\\d|\\s+by\\s+(?:upi|neft|imps|your|ur)\\b" +
    "|\\s+(?:in|to|into)\\s+(?:your|ur|a/c|ac|acct|account)\\b|\\s+(?:of|for)\\s+$CUR\\s*\\d|\\s+for\\s+(?:upi|auto[\\s-]?pay|payment|mandate|your|ur)\\b|\\s+and\\s+(?:credited|debited|is|was|has|got|earned|received)\\b" +
    "|\\s*[,(;!]|$INITIAL\\.|\\s+\\.|\\.\\s*(?:$|[\\d₹]|(?:tap|view|see|click|check|call|if|not|upi|ref|refno|utr|rrn|txn|transaction|refund|your|you|paid|sent|debited|avl|bal|available|balance|thank|thanks|dear|for|sms|money|imps|neft|rs|inr|to|it|it's)\\b)|\\s+-|$)"

  private val SBI_TRF_TO = Regex("\\btrf\\s+to\\s+(.+?)$END", IC)
  private val SBI_TRF_FROM = Regex("\\btrf\\s+from\\s+(.+?)$END", IC)
  private val ICICI_PAYEE = Regex(";\\s*(.+?)\\s+credited\\b", IC)
  private val VPA = Regex("\\bvpa\\s*:?\\s*([\\w.\\-]+@[\\w.\\-]+)", IC)
  private val TO_VPA = Regex("\\bto:?\\s+([\\w.\\-]+@[a-z][\\w]*)", IC)
  private val FROM_VPA = Regex("\\b(?:from|by)\\s+([\\w.\\-]+@[a-z][\\w]*)", IC)
  private val UPI_PATH = Regex("\\b(?:upi|imps|neft)/(?:[a-z0-9]{2,4}/)?\\d{6,}/([^/.\\n]+?)(?=/|\\.\\s|\\.$|\\s+(?i:not|bal|avl|ref)\\b|\\s+-|$)", IC)
  private val PAID_TO = Regex("\\b(?:paid|sent|transferred|payment)\\s+(?:of\\s+)?(?:$TAG\\s+)?to:?\\s+(.+?)$END", IC)
  private val BENEFICIARY = rx("\\b(?:beneficiary|payee|(?:a/c|acct|account)\\s+of)\\s+(?!(?:a/c|ac|acct|account)\\b)(.+?)$END")
  private val REQUEST_FROM = rx("\\brequest\\b(?:\\s+(?:of|for)\\s+$TAG)?\\s+from\\s+(.+?)(?=\\s+(?:approved|accepted|paid|has|is|was)\\b)")
  private val AT_MIXED = Regex("\\b(?:at|At)\\s+([A-Z][^,(;!]*?)(?i:$END)")
  private val FOR_MERCHANT = Regex("\\b(?i:towards|for)\\s+(?!(?i:rs|inr|upi|imps|neft|rtgs|pos|atm|ecom|txn|transaction|failed|your|the|order|bill|payment|purchase|any|dispute|more|details|other)\\b)([A-Z][^,(;!]*?)(?i:$END|(?=\\s+(?:mandate|autopay)\\b))")
  /** App names and headlines in front of the sentence: "Google Pay. ", "Payment received. " */
  private val HEADLINE = rx("^(?:(?:google\\s+pay|gpay|g\\s+pay|phonepe|whatsapp(?:\\s+business)?|paytm|bhim|amazon\\s+pay|payment\\s+(?:received|successful|sent)|money\\s+received|transaction\\s+successful|new\\s+payment)\\s*[.!:|\\-]+\\s+)+")
  private val GENERIC_TO = Regex("\\bto:?\\s+([A-Za-z][^,(;!]*?)$END", IC)
  private val AT_MERCHANT = Regex("\\b(?i:at|on)\\s+([A-Z][A-Z0-9&*'\\-]*(?:\\s+[A-Z0-9&*'\\-]+)*)(?=\\s+(?i:on|declined|not|avl|via|using|for)\\b|\\.\\s|\\.$|,|\\s*$)")
  private val PAID_YOU = Regex("^(.+?)\\s+(?:has\\s+)?(?:paid|sent)\\s+you\\b", IC)
  private val FROM_BY = Regex("\\b(?:from|by)\\s+([A-Za-z][^,(;!]*?)$END", IC)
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
      findMerchant(norm, type)
    } catch (e: Exception) {
      null
    }
  }

  private fun findMerchant(full: String, type: TxType): String? {
    val norm = HEADLINE.replace(full, "")
    return if (type == TxType.DEBIT) {
      first(norm, SBI_TRF_TO, ICICI_PAYEE, VPA, TO_VPA, UPI_PATH, PAID_TO)
        ?: atMerchant(norm)
        ?: first(norm, AT_MIXED, REQUEST_FROM, GENERIC_TO)
        ?: fromInfo(norm)
        ?: first(norm, FOR_MERCHANT)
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

package expo.modules.paishenative.statement.logic

import expo.modules.paishenative.logic.TxType

/**
 * Pure duplicate matching for PhonePe / Google Pay statement rows. No Android imports.
 *
 * His rules (statement import, points 5 to 7):
 *  1. Match by UTR / ref number first. If the payment is already in Paishe, never add it again,
 *     only fill in details that are missing there (a better name, the ref, the account).
 *     Never overwrite anything he edited by hand.
 *  2. No UTR match: compare amount + money direction + time. When that is the only link,
 *     we are not sure, so the row is a "Possible duplicate" and he decides.
 *  3. Failed payments are left out.
 *  4. Importing the same file again adds nothing (rows already imported match by UTR or
 *     transaction id, and a repeated line inside one file is counted once).
 */

enum class StatementApp { PHONEPE, GPAY }

/** How exact the row's time is. Some statements only give the date. */
enum class TimePrecision { MINUTE, DAY }

enum class RowStatus { SUCCESS, FAILED, PENDING }

data class StatementRow(
  val app: StatementApp,
  /** Line (or table row) number in the file, so an unreadable or doubtful row can be shown to him. */
  val lineNo: Int,
  val type: TxType,
  val amountPaise: Long,
  /** Epoch millis in the phone's time zone, from the statement (never "now"). */
  val time: Long,
  val timePrecision: TimePrecision = TimePrecision.MINUTE,
  val name: String?,
  /** UPI UTR / bank ref number. */
  val utr: String?,
  /** The app's own transaction id (PhonePe "T…", Google Pay "UPI transaction ID"). */
  val txnId: String?,
  val accountLast4: String?,
  val status: RowStatus = RowStatus.SUCCESS,
  /** The row's original text from the file, kept as he saw it. */
  val raw: String = "",
  /** The bank as the file names it ("State Bank of India"), if it does. */
  val bankName: String? = null,
)

/** A transaction already in Paishe, with what the matcher needs. */
data class KnownTx(
  val id: Long,
  val type: TxType,
  val amountPaise: Long,
  val time: Long,
  val upiRef: String?,
  val txnId: String? = null,
  val merchant: String?,
  val accountLast4: String?,
  /** Fields he changed by hand ("merchant", "account_last4", ...). These are never filled over. */
  val editedByHand: Set<String> = emptySet(),
)

sealed class RowMatch {
  abstract val row: StatementRow

  /** Not in Paishe yet: will be added on Import. */
  data class New(override val row: StatementRow) : RowMatch()

  /** Already in Paishe (same UTR or same transaction id). Only [fills] are written, nothing else. */
  data class Same(override val row: StatementRow, val txId: Long, val fills: Map<String, String>) : RowMatch()

  /** Same amount, direction and time, but no ref to prove it. He decides; not added by default. */
  data class Possible(override val row: StatementRow, val txId: Long) : RowMatch()

  /** Failed payment: left out. */
  data class Failed(override val row: StatementRow) : RowMatch()

  /** The same payment appears twice in this file: counted once. */
  data class RepeatInFile(override val row: StatementRow, val firstLineNo: Int) : RowMatch()
}

object StatementMatch {
  /** Statement time vs. SMS / notification time. Same window as live duplicates. */
  const val WINDOW_MS = 3 * 60 * 1000L
  private const val DAY_MS = 24 * 60 * 60 * 1000L

  /** Money out vs. money in. A statement "received" can be a refund in Paishe and the other way round. */
  private fun moneyIn(t: TxType) = t != TxType.DEBIT

  private fun normRef(s: String?): String? = s?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }

  fun matchAll(rows: List<StatementRow>, known: List<KnownTx>, dayOf: (Long) -> Long = { it / DAY_MS }): List<RowMatch> {
    val used = HashSet<Long>()
    val seenInFile = HashMap<String, Int>()
    val out = ArrayList<RowMatch>(rows.size)
    for (row in rows) {
      if (row.status == RowStatus.FAILED) { out.add(RowMatch.Failed(row)); continue }

      val key = fileKey(row)
      val first = key?.let { seenInFile[it] }
      if (first != null) { out.add(RowMatch.RepeatInFile(row, first)); continue }
      if (key != null) seenInFile[key] = row.lineNo

      val m = matchOne(row, known, used, dayOf)
      when (m) {
        is RowMatch.Same -> used.add(m.txId)
        is RowMatch.Possible -> used.add(m.txId)
        else -> {}
      }
      out.add(m)
    }
    return out
  }

  /** Two lines are the same payment if they share a ref or transaction id and direction. */
  private fun fileKey(r: StatementRow): String? {
    val dir = if (moneyIn(r.type)) "IN" else "OUT"
    normRef(r.utr)?.let { return "U|$dir|$it" }
    normRef(r.txnId)?.let { return "T|$dir|$it" }
    return null
  }

  private fun matchOne(row: StatementRow, known: List<KnownTx>, used: Set<Long>, dayOf: (Long) -> Long): RowMatch {
    val rIn = moneyIn(row.type)
    val utr = normRef(row.utr)
    val tid = normRef(row.txnId)

    // 1. UTR first, then the app's transaction id (set by an earlier import of a statement).
    val byRef = known.firstOrNull { k ->
      k.id !in used && moneyIn(k.type) == rIn &&
        ((utr != null && normRef(k.upiRef) == utr) || (tid != null && normRef(k.txnId) == tid))
    }
    if (byRef != null) return RowMatch.Same(row, byRef.id, fills(row, byRef))

    // 2. Amount + direction + time. Never pair two payments that carry two different refs.
    val candidates = known.filter { k ->
      k.id !in used && moneyIn(k.type) == rIn && k.amountPaise == row.amountPaise &&
        !(utr != null && k.upiRef != null && normRef(k.upiRef) != utr) &&
        when (row.timePrecision) {
          TimePrecision.MINUTE -> kotlin.math.abs(k.time - row.time) <= WINDOW_MS
          TimePrecision.DAY -> dayOf(k.time) == dayOf(row.time)
        }
    }
    val closest = candidates.minByOrNull { kotlin.math.abs(it.time - row.time) }
    if (closest != null) return RowMatch.Possible(row, closest.id)

    return RowMatch.New(row)
  }

  /** Missing details the statement can add. Never a field he edited, never one that already has a value (except a poor name). */
  fun fills(row: StatementRow, k: KnownTx): Map<String, String> {
    val f = LinkedHashMap<String, String>()
    val name = row.name?.trim()?.takeIf { it.isNotEmpty() }
    if (name != null && "merchant" !in k.editedByHand && isPoorName(k.merchant) && !isPoorName(name)) f["merchant"] = name
    if (k.upiRef.isNullOrBlank() && "upi_ref" !in k.editedByHand) row.utr?.trim()?.takeIf { it.isNotEmpty() }?.let { f["upi_ref"] = it }
    if (k.txnId.isNullOrBlank()) row.txnId?.trim()?.takeIf { it.isNotEmpty() }?.let { f["txn_id"] = it }
    if (k.accountLast4.isNullOrBlank() && "account_last4" !in k.editedByHand) row.accountLast4?.takeIf { it.isNotBlank() }?.let { f["account_last4"] = it }
    return f
  }

  /** No name, "Unknown…", a bare UPI id, or mostly digits / codes. */
  fun isPoorName(s: String?): Boolean {
    val t = s?.trim().orEmpty()
    if (t.isEmpty()) return true
    if (t.startsWith("unknown", ignoreCase = true)) return true
    if (Regex("^[\\w.\\-]+@[\\w.\\-]+$").matches(t)) return true
    val letters = t.count { it.isLetter() }
    val digits = t.count { it.isDigit() }
    return letters < 3 || digits > letters
  }
}

/** What the Preview screen shows before anything is saved. Kept = Earned + Refunds - Spent (new rows only). */
data class StatementSummary(
  val app: StatementApp,
  val lines: Int,
  val found: Int,
  val fromTime: Long?,
  val toTime: Long?,
  val newCount: Int,
  val alreadyInPaishe: Int,
  val possibleDuplicates: Int,
  val failedLeftOut: Int,
  val repeatsInFile: Int,
  val notUnderstood: Int,
  val spentPaise: Long,
  val earnedPaise: Long,
  val refundsPaise: Long,
  /** Already-saved payments that will get a missing detail (name, ref, account) from the file. */
  val detailsToFill: Int,
)

object StatementSummaries {
  fun of(read: StatementRead, matches: List<RowMatch>, lines: Int): StatementSummary {
    val ok = read.rows.filter { it.status != RowStatus.FAILED }
    val news = matches.filterIsInstance<RowMatch.New>().map { it.row }
    return StatementSummary(
      app = read.app,
      lines = lines,
      found = read.rows.size,
      fromTime = ok.minOfOrNull { it.time },
      toTime = ok.maxOfOrNull { it.time },
      newCount = news.size,
      alreadyInPaishe = matches.count { it is RowMatch.Same },
      possibleDuplicates = matches.count { it is RowMatch.Possible },
      failedLeftOut = matches.count { it is RowMatch.Failed },
      repeatsInFile = matches.count { it is RowMatch.RepeatInFile },
      notUnderstood = read.issues.size,
      spentPaise = news.filter { it.type == TxType.DEBIT }.sumOf { it.amountPaise },
      earnedPaise = news.filter { it.type == TxType.CREDIT }.sumOf { it.amountPaise },
      refundsPaise = news.filter { it.type == TxType.REFUND }.sumOf { it.amountPaise },
      detailsToFill = matches.count { it is RowMatch.Same && it.fills.isNotEmpty() },
    )
  }
}

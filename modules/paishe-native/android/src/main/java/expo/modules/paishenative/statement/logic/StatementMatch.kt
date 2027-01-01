package expo.modules.paishenative.statement.logic

import expo.modules.paishenative.logic.TxType

/**
 * PhonePe / Google Pay statement rows and what happened to each. No Android imports.
 * Matching against saved payments is the same as for live alerts (ledger.Ledger).
 * Here: failed payments are left out and a line repeated inside one file counts once.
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

sealed class RowMatch {
  abstract val row: StatementRow

  /** Not in Paishe yet: added. */
  data class New(override val row: StatementRow) : RowMatch()

  /** Proven to be in Paishe already. Only missing details are filled. */
  data class Same(override val row: StatementRow, val txId: Long, val fills: Map<String, String>) : RowMatch()

  /** Might be [txId]: added, and asked about in Needs review. */
  data class Possible(override val row: StatementRow, val txId: Long) : RowMatch()

  /** Failed payment: left out. */
  data class Failed(override val row: StatementRow) : RowMatch()

  /** The same payment appears twice in this file: counted once. */
  data class RepeatInFile(override val row: StatementRow, val firstLineNo: Int) : RowMatch()
}

object StatementMatch {
  /** Lines that repeat an earlier line's ref or transaction id (same direction): line -> first line. */
  fun repeats(rows: List<StatementRow>): Map<Int, Int> {
    val seen = HashMap<String, Int>()
    val out = HashMap<Int, Int>()
    for (row in rows) {
      if (row.status == RowStatus.FAILED) continue
      val dir = if (row.type != TxType.DEBIT) "IN" else "OUT"
      val id = row.utr?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }?.let { "U|$dir|$it|${row.amountPaise}" }
        ?: row.txnId?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }?.let { "T|$dir|$it|${row.amountPaise}" }
        ?: continue
      val first = seen[id]
      if (first != null) out[row.lineNo] = first else seen[id] = row.lineNo
    }
    return out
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

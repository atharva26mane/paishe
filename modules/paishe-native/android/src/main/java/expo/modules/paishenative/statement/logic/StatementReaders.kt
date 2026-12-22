package expo.modules.paishenative.statement.logic

import expo.modules.paishenative.logic.TxType
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * PhonePe and Google Pay statement layouts (PDF), written from his samples (Dec 2026).
 * Pure logic: works on [TextRow]s from [PdfLines]. No Android imports.
 *
 * Never guesses: a line that starts like a payment but can't be read fully (amount, date,
 * direction) is reported in [StatementRead.issues] with its page and line, and is not imported.
 */

data class ReadIssue(val page: Int, val lineNo: Int, val text: String, val reason: String)

data class StatementRead(
  val app: StatementApp,
  val rows: List<StatementRow>,
  val issues: List<ReadIssue>,
  /** Totals printed at the top of the file (Google Pay only), to check our own sums. */
  val fileSentPaise: Long? = null,
  val fileReceivedPaise: Long? = null,
)

object StatementReaders {
  /** Which app made this file, from its title and table header. Null = not a statement we know. */
  fun detect(rows: List<TextRow>): StatementApp? {
    val head = rows.take(12).map { it.text.lowercase(Locale.ROOT) }
    return when {
      head.any { it.startsWith("transaction statement for") } &&
        head.any { it.startsWith("date transaction details type amount") } -> StatementApp.PHONEPE
      head.any { it.startsWith("transaction statement") } &&
        head.any { it.startsWith("date & time transaction details amount") } -> StatementApp.GPAY
      else -> null
    }
  }

  fun read(rows: List<TextRow>, zone: ZoneId): StatementRead? = when (detect(rows)) {
    StatementApp.PHONEPE -> PhonePeReader.read(rows, zone)
    StatementApp.GPAY -> GPayReader.read(rows, zone)
    null -> null
  }

  // ---- shared helpers ----

  /** "₹1,250.5" -> 125050. Only plain money: digits with Indian/western commas, up to 2 decimals. */
  fun amount(s: String): Long? {
    val t = s.trim().removePrefix("₹").removePrefix("Rs.").removePrefix("Rs").removePrefix("INR").trim()
    if (!Regex("^\\d{1,3}(,\\d{2,3})*(\\.\\d{1,2})?$|^\\d+(\\.\\d{1,2})?$").matches(t)) return null
    val clean = t.replace(",", "")
    val parts = clean.split('.')
    val rupees = parts[0].toLongOrNull() ?: return null
    val paise = if (parts.size > 1) parts[1].padEnd(2, '0').toLong() else 0L
    val v = rupees * 100 + paise
    return if (v > 0) v else null
  }

  /** Money cell at the end of a line: "₹45", "₹1,250.50" (some phones lose the ₹ sign, so one odd char is allowed). */
  val AMOUNT_TAIL = Regex("(?:₹|Rs\\.?|INR|\\uFFFD|\\?)?\\s?(\\d[\\d,]*(?:\\.\\d{1,2})?)$")

  fun time(s: String): LocalTime? = try {
    LocalTime.parse(s.trim().uppercase(Locale.ROOT).replace(Regex("\\s+"), " "), DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH))
  } catch (_: DateTimeParseException) {
    null
  }

  fun epoch(date: LocalDate, time: LocalTime?, zone: ZoneId): Long =
    LocalDateTime.of(date, time ?: LocalTime.NOON).atZone(zone).toInstant().toEpochMilli()

  fun lastDigits(s: String): String? = Regex("(\\d{2,4})\\s*$").find(s.trim())?.groupValues?.get(1)

  internal val PAGE_NOISE = listOf(
    Regex("^page \\d+ of \\d+$", RegexOption.IGNORE_CASE),
  )
}

object PhonePeReader {
  private val DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)
  private val HEAD = Regex("^([A-Z][a-z]{2} \\d{1,2}, \\d{4})\\s+(.+?)\\s+(DEBIT|CREDIT)\\s+(.+)$")
  private val DATE_START = Regex("^[A-Z][a-z]{2} \\d{1,2}, \\d{4}\\b")
  private val TIME_START = Regex("^\\d{1,2}:\\d{2}\\s?[ap]m\\b", RegexOption.IGNORE_CASE)

  fun read(rows: List<TextRow>, zone: ZoneId): StatementRead {
    val out = ArrayList<StatementRow>()
    val issues = ArrayList<ReadIssue>()
    var cur: Block? = null

    fun close() {
      val b = cur ?: return
      cur = null
      b.toRow(zone)?.let { out.add(it) } ?: issues.add(ReadIssue(b.page, b.lineNo, b.raw(), b.problem ?: "Couldn't read this payment"))
    }

    for (r in rows) {
      val text = r.text.trim()
      if (text.isEmpty() || isNoise(text)) continue
      val h = HEAD.find(text)
      if (h != null && DATE_START.containsMatchIn(text)) {
        close()
        cur = Block(r.page, r.lineNo, h.groupValues[1], h.groupValues[2].trim(), h.groupValues[3], h.groupValues[4].trim(), text)
        continue
      }
      if (DATE_START.containsMatchIn(text)) {
        // Starts like a payment, but the amount or DEBIT/CREDIT is missing: never guess.
        close()
        issues.add(ReadIssue(r.page, r.lineNo, text, "This line looks like a payment, but its amount or type can't be read"))
        continue
      }
      val b = cur ?: continue // text outside a payment (title, period, disclaimer)
      b.lines.add(text)
      val first = r.cells.firstOrNull().orEmpty()
      when {
        TIME_START.containsMatchIn(first) -> {
          b.time = StatementReaders.time(TIME_START.find(first)!!.value)
          // A long name wraps onto the time line: "08:15 pm | …rest of name"
          val rest = r.cells.drop(1).filterNot { it.startsWith("Transaction ID", true) }
          if (b.txnId == null && rest.isNotEmpty()) b.detailsMore.add(rest.joinToString(" "))
          r.cells.firstOrNull { it.startsWith("Transaction ID", true) }?.let { b.txnId = idAfter(it, "Transaction ID") }
        }
        text.startsWith("Transaction ID", true) -> b.txnId = idAfter(text, "Transaction ID")
        text.startsWith("UTR No", true) -> b.utr = Regex("UTR No\\.?\\s*:?\\s*(\\S+)", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)
        text.startsWith("Paid by", true) || text.startsWith("Credited to", true) || text.startsWith("Debited from", true) ->
          b.account = StatementReaders.lastDigits(text)
        Regex("\\bfailed\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) -> b.failed = true
        b.txnId == null && b.utr == null -> b.detailsMore.add(text) // name wrapped to its own line
        else -> {} // extra info like "Jio Prepaid Reference ID …"
      }
    }
    close()
    return StatementRead(StatementApp.PHONEPE, out, issues)
  }

  private fun idAfter(s: String, label: String): String? =
    s.substring(label.length).trim().removePrefix(":").trim().split(Regex("\\s+")).firstOrNull()?.takeIf { it.isNotEmpty() }

  private fun isNoise(t: String): Boolean =
    StatementReaders.PAGE_NOISE.any { it.matches(t) } ||
      t.startsWith("Date Transaction Details Type Amount") ||
      t.startsWith("This is a system generated statement") ||
      t.startsWith("This is an automatically generated statement")

  private class Block(
    val page: Int,
    val lineNo: Int,
    val date: String,
    val details: String,
    val type: String,
    val amountText: String,
    head: String,
  ) {
    val lines = mutableListOf(head)
    val detailsMore = ArrayList<String>()
    var time: LocalTime? = null
    var txnId: String? = null
    var utr: String? = null
    var account: String? = null
    var failed = false
    var problem: String? = null

    fun raw() = lines.joinToString("\n")

    fun toRow(zone: ZoneId): StatementRow? {
      val paise = StatementReaders.amount(amountText) ?: run { problem = "The amount can't be read"; return null }
      val d = try { LocalDate.parse(date, DATE) } catch (_: DateTimeParseException) { problem = "The date can't be read"; return null }
      val fullDetails = (listOf(details) + detailsMore).joinToString(" ").replace(Regex("\\s+"), " ").trim()
      val (verb, name) = split(fullDetails)
      val txType = when {
        type == "DEBIT" -> TxType.DEBIT
        verb.startsWith("refund", true) -> TxType.REFUND
        else -> TxType.CREDIT
      }
      return StatementRow(
        app = StatementApp.PHONEPE,
        lineNo = lineNo,
        type = txType,
        amountPaise = paise,
        time = StatementReaders.epoch(d, time, zone),
        timePrecision = if (time != null) TimePrecision.MINUTE else TimePrecision.DAY,
        name = name,
        utr = utr,
        txnId = txnId,
        accountLast4 = account,
        status = if (failed) RowStatus.FAILED else RowStatus.SUCCESS,
        raw = raw(),
      )
    }

    private fun split(d: String): Pair<String, String?> {
      val verbs = listOf("Paid to", "Received from", "Transfer to", "Payment to", "Refund from", "Refund received from", "Sent to")
      verbs.firstOrNull { d.startsWith("$it ", true) }?.let { return it to d.substring(it.length).trim().ifEmpty { null } }
      if (d.startsWith("Mobile recharged", true)) return "Mobile recharged" to "Mobile recharge"
      return "" to d.ifEmpty { null }
    }
  }
}

object GPayReader {
  private val DATE = DateTimeFormatter.ofPattern("d MMM, yyyy", Locale.ENGLISH)
  private val DATE_START = Regex("^\\d{1,2} [A-Z][a-z]{2}, \\d{4}\\b")
  private val TIME_START = Regex("^\\d{1,2}:\\d{2}\\s?[AP]M\\b", RegexOption.IGNORE_CASE)
  private val PERIOD = Regex("^\\d{1,2} \\w+ \\d{4} - \\d{1,2} \\w+ \\d{4}$")

  fun read(rows: List<TextRow>, zone: ZoneId): StatementRead {
    val out = ArrayList<StatementRow>()
    val issues = ArrayList<ReadIssue>()
    var sent: Long? = null
    var received: Long? = null
    var cur: Block? = null

    fun close() {
      val b = cur ?: return
      cur = null
      b.toRow(zone)?.let { out.add(it) } ?: issues.add(ReadIssue(b.page, b.lineNo, b.raw(), b.problem ?: "Couldn't read this payment"))
    }

    for (r in rows) {
      val text = r.text.trim()
      if (text.isEmpty()) continue
      // "01 November 2026 - 30 November 2026 | ₹6,727 | ₹535": the file's own totals
      if (r.cells.size >= 3 && PERIOD.matches(r.cells[0])) {
        sent = StatementReaders.amount(r.cells[1].replace("\uFFFD", "").replace("?", ""))
        received = StatementReaders.amount(r.cells[2].replace("\uFFFD", "").replace("?", ""))
        continue
      }
      if (StatementReaders.PAGE_NOISE.any { it.matches(text) } || text.startsWith("Date & time Transaction details Amount")) continue
      if (text.startsWith("Note:") || text.startsWith("received. Any payments")) { close(); continue }
      if (DATE_START.containsMatchIn(text)) {
        close()
        val date = DATE_START.find(text)!!.value
        val am = StatementReaders.AMOUNT_TAIL.find(text)
        val details = if (am != null) text.substring(date.length, am.range.first).trim() else ""
        if (am == null || details.isEmpty()) {
          issues.add(ReadIssue(r.page, r.lineNo, text, "This line looks like a payment, but its amount can't be read"))
          continue
        }
        cur = Block(r.page, r.lineNo, date, details, am.groupValues[1], text)
        continue
      }
      val b = cur ?: continue
      b.lines.add(text)
      val first = r.cells.firstOrNull().orEmpty()
      when {
        TIME_START.containsMatchIn(first) -> {
          b.time = StatementReaders.time(TIME_START.find(first)!!.value)
          r.cells.drop(1).forEach { c -> b.take(c) }
        }
        else -> b.take(text)
      }
    }
    close()
    return StatementRead(StatementApp.GPAY, out, issues, sent, received)
  }

  private class Block(val page: Int, val lineNo: Int, val date: String, val details: String, val amountText: String, head: String) {
    val lines = mutableListOf(head)
    val detailsMore = ArrayList<String>()
    var time: LocalTime? = null
    var utr: String? = null
    var account: String? = null
    var bankName: String? = null
    var failed = false
    var problem: String? = null

    fun raw() = lines.joinToString("\n")

    fun take(t: String) {
      when {
        t.startsWith("UPI reference number", true) || t.startsWith("UPI transaction ID", true) ->
          utr = t.substringAfter(':', "").trim().split(Regex("\\s+")).firstOrNull()?.takeIf { it.isNotEmpty() }
        // The bank line: "Paid by <bank> 1234" (money out) or "Paid to <bank> 1234" (money in), after the ref.
        utr != null && (t.startsWith("Paid by ", true) || t.startsWith("Paid to ", true) || t.startsWith("Credited to ", true)) ->
          run {
            account = StatementReaders.lastDigits(t)
            bankName = t.replace(Regex("^(Paid by|Paid to|Credited to)\\s+", RegexOption.IGNORE_CASE), "")
              .replace(Regex("\\s*\\d{2,4}\\s*$"), "").trim().ifEmpty { null }
          }
        Regex("\\bfailed\\b", RegexOption.IGNORE_CASE).containsMatchIn(t) -> failed = true
        utr == null -> detailsMore.add(t) // a long name wrapped onto the next line
        else -> {}
      }
    }

    fun toRow(zone: ZoneId): StatementRow? {
      val paise = StatementReaders.amount(amountText) ?: run { problem = "The amount can't be read"; return null }
      val d = try { LocalDate.parse(date, DATE) } catch (_: DateTimeParseException) { problem = "The date can't be read"; return null }
      val full = (listOf(details) + detailsMore).joinToString(" ").replace(Regex("\\s+"), " ").trim()
      // Google Pay has no DEBIT/CREDIT column: the direction comes only from these words.
      val (type, name) = when {
        full.startsWith("Paid to ", true) -> TxType.DEBIT to full.substring(8)
        full.startsWith("Sent to ", true) -> TxType.DEBIT to full.substring(8)
        full.startsWith("Received from ", true) -> TxType.CREDIT to full.substring(14)
        else -> { problem = "Paishe doesn't know if this is money in or out yet"; return null }
      }
      return StatementRow(
        app = StatementApp.GPAY,
        lineNo = lineNo,
        type = type,
        amountPaise = paise,
        time = StatementReaders.epoch(d, time, zone),
        timePrecision = if (time != null) TimePrecision.MINUTE else TimePrecision.DAY,
        name = name.trim().ifEmpty { null },
        utr = utr,
        txnId = null,
        accountLast4 = account,
        status = if (failed) RowStatus.FAILED else RowStatus.SUCCESS,
        raw = raw(),
        bankName = bankName,
      )
    }
  }
}

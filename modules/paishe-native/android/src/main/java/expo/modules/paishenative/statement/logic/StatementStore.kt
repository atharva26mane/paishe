package expo.modules.paishenative.statement.logic

import expo.modules.paishenative.history.HistoryStore
import expo.modules.paishenative.ledger.Alert
import expo.modules.paishenative.ledger.Kind
import expo.modules.paishenative.ledger.Ledger
import expo.modules.paishenative.history.SqlDb
import expo.modules.paishenative.history.l
import expo.modules.paishenative.history.long
import expo.modules.paishenative.history.one
import expo.modules.paishenative.history.s
import expo.modules.paishenative.logic.ParsedTx
import expo.modules.paishenative.logic.TxType
import java.time.ZoneId

data class StatementCommit(val importId: Long, val added: Int, val filled: Int, val already: Int, val toReview: Int)

data class StatementUndo(val removed: Int, val kept: Int, val restored: Int)

/**
 * Saves a statement import and undoes it. Pure Kotlin on [SqlDb] (JVM tested with sqlite-jdbc).
 *
 *  - new payments are saved as IMPORTED (never Pending, never reminded, no popup), source STATEMENT
 *  - names: same cleaning, name key, joins and "category once per name" rules as the SMS scan
 *  - every row goes through the same matching as live alerts ([Ledger]): joined only with proof,
 *    "might be the same" waits in Needs review
 *  - a payment already in Paishe only gets details it was missing, and Undo puts those back
 *  - Undo keeps payments edited by hand
 */
class StatementStore(
  val db: SqlDb,
  private val zone: ZoneId = ZoneId.systemDefault(),
  private val clock: () -> Long = { System.currentTimeMillis() },
) {
  private class TrialRun(val result: Pair<List<RowMatch>, StatementSummary>) : RuntimeException()

  /**
   * What Import would do: the import itself, run and then rolled back, so the numbers can't differ from
   * what gets saved. Writes nothing.
   */
  fun preview(read: StatementRead, lines: Int): Pair<List<RowMatch>, StatementSummary> {
    try {
      db.tx<Unit> {
        val done = apply(read, null)
        val summary = StatementSummaries.of(read, done.matches, lines)
        fun sum(type: TxType) = db.long(
          "SELECT COALESCE(SUM(t.amount_paise),0) FROM payments t LEFT JOIN categories c ON c.id=t.category_id " +
            "WHERE t.stmt_import_id=? AND t.type=? AND t.out_of_totals IS NULL AND t.held=0 AND COALESCE(c.skip_totals,0)=0",
          done.importId, type.name,
        ) ?: 0L
        throw TrialRun(
          done.matches to summary.copy(spentPaise = sum(TxType.DEBIT), earnedPaise = sum(TxType.CREDIT), refundsPaise = sum(TxType.REFUND)),
        )
      }
    } catch (t: TrialRun) {
      return t.result
    }
    error("Preview failed")
  }

  companion object {
    const val SOURCE = "STATEMENT"
    /**
     * A row of statement_fills that is not a filled detail: this import also has the line kept as
     * evidence [new_value], which another import brought in.
     */
    private const val ALSO_SEEN = "also_seen"
    fun appName(app: StatementApp) = if (app == StatementApp.PHONEPE) "PhonePe" else "Google Pay"

    /** "State Bank of India 1111" -> "SBI". Google Pay writes the bank's full name; Paishe's other screens use short names. */
    private val BANK_NAMES = listOf(
      "state bank of india" to "SBI", "sbi" to "SBI", "icici" to "ICICI", "hdfc" to "HDFC", "axis" to "Axis",
      "kotak" to "Kotak", "punjab national" to "PNB", "bank of baroda" to "Bank of Baroda", "canara" to "Canara",
      "union bank" to "Union Bank", "idfc" to "IDFC FIRST", "yes bank" to "Yes Bank", "indusind" to "IndusInd",
      "paytm payments" to "Paytm", "airtel payments" to "Airtel Payments", "federal" to "Federal", "bank of india" to "Bank of India",
      "indian overseas" to "IOB", "central bank" to "Central Bank", "au small" to "AU Bank", "rbl" to "RBL", "idbi" to "IDBI",
    )

    fun bankFromText(text: String?): String? {
      val t = text?.lowercase() ?: return null
      return BANK_NAMES.firstOrNull { t.contains(it.first) }?.second
    }
  }

  /** Bank for a row: Google Pay names it; PhonePe only shows the account, so use the bank already known for that account. */
  fun bankFor(row: StatementRow): String {
    bankFromText(row.bankName)?.let { return it }
    val acct = row.accountLast4
    if (!acct.isNullOrBlank()) {
      db.one(
        "SELECT bank, COUNT(*) AS n FROM transactions WHERE account_last4 IS NOT NULL AND (account_last4=? OR account_last4 LIKE ?) " +
          "AND bank IS NOT NULL AND bank NOT IN ('Unknown','Cash','PhonePe','Google Pay','GPay','WhatsApp','App') GROUP BY bank ORDER BY n DESC LIMIT 1",
        acct, "%$acct",
      )?.s("bank")?.let { return it }
    }
    return row.bankName ?: appName(row.app)
  }

  private data class Done(val importId: Long, val matches: List<RowMatch>, val added: Int, val filled: Int, val already: Int, val toReview: Int)

  /** Puts every row through the same matching as live alerts. */
  private fun apply(read: StatementRead, backupPath: String?): Done {
    val ledger = Ledger(db, zone, clock)
    return ledger.batch {
      val now = clock()
      val ok = read.rows.filter { it.status == RowStatus.SUCCESS }
      val failed = read.rows.count { it.status == RowStatus.FAILED }
      val importId = db.insert(
        "INSERT INTO statement_imports(app,status,imported_at,from_time,to_time,found,failed_count,unrec_count,backup_path) " +
          "VALUES(?,'IMPORTED',?,?,?,?,?,?,?)",
        read.app.name, now, ok.minOfOrNull { it.time }, ok.maxOfOrNull { it.time }, read.rows.size, failed, read.issues.size, backupPath,
      )
      val claimed = HashSet<Long>()
      val repeats = StatementMatch.repeats(read.rows)
      val matches = ArrayList<RowMatch>()
      var added = 0
      var filled = 0
      var already = 0
      var toReview = 0
      for (row in read.rows) {
        if (row.status == RowStatus.FAILED) { matches.add(RowMatch.Failed(row)); continue }
        val first = repeats[row.lineNo]
        if (first != null) { matches.add(RowMatch.RepeatInFile(row, first)); continue }
        val app = appName(row.app)
        val text = row.raw.ifBlank { "$app line ${row.lineNo}: ${row.amountPaise} ${row.name.orEmpty()}" }
        val parsed = ParsedTx(
          type = row.type, amountPaise = row.amountPaise, merchantOrPerson = row.name, accountLast4 = row.accountLast4, upiRef = row.utr,
          balanceAfterPaise = null, rawText = text, source = SOURCE, sender = bankFromText(row.bankName) ?: row.bankName, time = row.time,
          appTxnId = row.txnId,
        )
        val joinsBefore = db.long("SELECT COALESCE(MAX(id),0) FROM joins")!!
        val out = ledger.ingest(
          Alert(Ledger.STATEMENT, app, text, receivedAt = row.time, sentAt = row.time, stmtImportId = importId, parsed = parsed),
          claimed,
        )
        when (out.kind) {
          Kind.NEW -> { added++; matches.add(RowMatch.New(row)) }
          Kind.ASK -> { added++; toReview++; matches.add(RowMatch.Possible(row, out.candidates.first())) }
          else -> {
            already++
            if (out.kind == Kind.REPEAT) out.evidenceId?.let { alsoSeen(importId, it) }
            val changed = db.long("SELECT COUNT(*) FROM joins WHERE id>?", joinsBefore)!! > 0
            if (changed) filled++
            matches.add(RowMatch.Same(row, out.txId ?: 0L, emptyMap()))
          }
        }
      }
      db.exec(
        "UPDATE statement_imports SET new_count=?, already_count=?, filled_count=?, possible_added=? WHERE id=?",
        added, already, filled, toReview, importId,
      )
      Done(importId, matches, added, filled, already, toReview)
    }
  }

  private fun alsoSeen(importId: Long, evidenceId: Long) {
    db.exec(
      "INSERT INTO statement_fills(import_id,tx_id,field,new_value) SELECT ?, COALESCE(tx_id,0), ?, id FROM evidence " +
        "WHERE id=? AND COALESCE(stmt_import_id,-1)<>?",
      importId, ALSO_SEEN, evidenceId, importId,
    )
  }

  /**
   * Before [importId] is undone: every line that another import also has goes to that import, with the
   * payment it made. Returns how many payments stay because of it.
   */
  private fun handOver(importId: Long): Int {
    db.exec("DELETE FROM statement_fills WHERE import_id=? AND field=?", importId, ALSO_SEEN)
    val lines = db.query(
      "SELECT e.id AS id, e.tx_id AS tx_id, MIN(f.import_id) AS heir FROM statement_fills f JOIN statement_imports i ON i.id=f.import_id " +
        "JOIN evidence e ON e.id=CAST(f.new_value AS INTEGER) " +
        "WHERE f.field=? AND i.status='IMPORTED' AND e.stmt_import_id=? GROUP BY e.id, e.tx_id",
      ALSO_SEEN, importId,
    )
    var stay = 0
    for (e in lines) {
      val heir = e.l("heir")!!
      db.exec("UPDATE evidence SET stmt_import_id=? WHERE id=?", heir, e.l("id"))
      db.exec("DELETE FROM statement_fills WHERE import_id=? AND field=? AND new_value=?", heir, ALSO_SEEN, e.l("id").toString())
      // the payment it is under now, and the one it was under before he joined that into another
      val payments = db.query(
        "SELECT c.old_value AS id FROM join_changes c JOIN joins j ON j.id=c.join_id WHERE c.tbl='evidence' AND c.col='tx_id' AND c.row_id=? AND j.undone_at IS NULL",
        e.l("id"),
      ).mapNotNull { it.l("id") } + listOfNotNull(e.l("tx_id"))
      for (id in payments.distinct()) {
        stay += db.update(
          "UPDATE transactions SET stmt_import_id=? WHERE id=? AND stmt_import_id=? AND deleted_at IS NULL AND merged_into IS NULL", heir, id, importId,
        )
        db.exec("UPDATE transactions SET stmt_import_id=? WHERE id=? AND stmt_import_id=?", heir, id, importId)
      }
    }
    return stay
  }

  /**
   * Saves the import. Rows that might already be saved are added but not counted until he answers
   * in Needs review.
   */
  fun commit(read: StatementRead, backupPath: String?): StatementCommit = db.tx {
    val d = apply(read, backupPath)
    StatementCommit(d.importId, d.added, d.filled, d.already, d.toReview)
  }

  /**
   * Removes the payments this import added and puts back details it filled in. Kept: payments edited
   * by hand, payments something else also reported (another statement with the very same line included), and ones he deleted (so they don't come back).
   */
  fun undo(importId: Long): StatementUndo = db.tx {
    val imp = db.one("SELECT status FROM statement_imports WHERE id=?", importId) ?: error("No such import")
    check(imp.s("status") == "IMPORTED") { "Only a finished import can be undone" }
    val ledger = Ledger(db, zone, clock)
    var restored = 0
    var kept = handOver(importId)
    ledger.releaseImport("stmt_import_id", importId)
    // details an import made before version 4 filled in; only if nothing changed them since
    for (f in db.query("SELECT * FROM statement_fills WHERE import_id=? ORDER BY id DESC", importId)) {
      val col = f.s("field")!!
      if (col !in setOf("merchant", "merchant_raw", "name_key", "upi_ref", "account_last4", "txn_id")) continue
      restored += db.update(
        "UPDATE transactions SET $col=? WHERE id=? AND $col IS ? AND user_edited=0",
        f.s("old_value"), f.l("tx_id"), f.s("new_value"),
      )
    }
    for (e in db.query(
      "SELECT e.id AS id FROM evidence e JOIN transactions t ON t.id=e.tx_id WHERE e.stmt_import_id=? AND COALESCE(t.stmt_import_id,-1)<>? AND t.deleted_at IS NULL",
      importId, importId,
    )) {
      for (j in db.query("SELECT id FROM joins WHERE evidence_id=? AND undone_at IS NULL", e.l("id"))) {
        if (ledger.undoJoin(j.l("id")!!)) restored++
      }
      db.exec("DELETE FROM evidence WHERE id=?", e.l("id"))
    }
    var removed = 0
    for (t in db.query("SELECT id, user_edited, deleted_at, merged_into FROM transactions WHERE stmt_import_id=?", importId)) {
      val id = t.l("id")!!
      if (t["deleted_at"] != null || t["merged_into"] != null) continue
      if (t.l("user_edited") == 1L) { kept++; continue }
      val elsewhere = db.long("SELECT COUNT(*) FROM evidence WHERE tx_id=? AND (stmt_import_id IS NULL OR stmt_import_id<>?)", id, importId)!! > 0
      if (elsewhere) {
        // another statement or a live alert also has this payment: it stays, under the other one
        val other = db.one("SELECT stmt_import_id AS s FROM evidence WHERE tx_id=? AND stmt_import_id IS NOT NULL AND stmt_import_id<>?", id, importId)?.l("s")
        db.exec("UPDATE transactions SET stmt_import_id=? WHERE id=?", other, id)
        db.exec("DELETE FROM evidence WHERE tx_id=? AND stmt_import_id=?", id, importId)
        kept++
        continue
      }
      HistoryStore(db, clock).removePayment(id)
      removed++
    }
    ledger.recompute()
    db.exec("UPDATE statement_imports SET status='UNDONE', undone_at=?, kept_count=? WHERE id=?", clock(), kept, importId)
    StatementUndo(removed, kept, restored)
  }
}

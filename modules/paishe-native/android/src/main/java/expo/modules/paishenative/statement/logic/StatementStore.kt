package expo.modules.paishenative.statement.logic

import expo.modules.paishenative.history.HistoryStore
import expo.modules.paishenative.history.SqlDb
import expo.modules.paishenative.history.l
import expo.modules.paishenative.history.long
import expo.modules.paishenative.history.one
import expo.modules.paishenative.history.s
import expo.modules.paishenative.logic.Names
import expo.modules.paishenative.logic.OwnNames
import expo.modules.paishenative.logic.Roles
import expo.modules.paishenative.logic.TxType
import java.time.Instant
import java.time.ZoneId

data class StatementCommit(val importId: Long, val added: Int, val filled: Int, val already: Int, val possibleAdded: Int)

data class StatementUndo(val removed: Int, val kept: Int, val restored: Int)

/**
 * Saves a statement import and undoes it. Pure Kotlin on [SqlDb] (JVM tested with sqlite-jdbc).
 *
 *  - new payments are saved as IMPORTED (never Pending, never reminded, no popup), source STATEMENT
 *  - names: same cleaning, name key, joins and "category once per name" rules as the SMS scan
 *  - a payment already in Paishe only gets details it was missing, and Undo puts those back
 *  - Undo keeps payments edited by hand
 */
class StatementStore(
  val db: SqlDb,
  private val zone: ZoneId = ZoneId.systemDefault(),
  private val clock: () -> Long = { System.currentTimeMillis() },
) {
  private val history = HistoryStore(db, clock)
  private val dayOf = { t: Long -> Instant.ofEpochMilli(t).atZone(zone).toLocalDate().toEpochDay() }

  /** What Import would do. Writes nothing. */
  fun preview(read: StatementRead, lines: Int): Pair<List<RowMatch>, StatementSummary> {
    val matches = StatementMatch.matchAll(read.rows, known(read.rows), dayOf)
    return matches to StatementSummaries.of(read, matches, lines)
  }

  companion object {
    const val SOURCE = "STATEMENT"
    fun appName(app: StatementApp) = if (app == StatementApp.PHONEPE) "PhonePe" else "Google Pay"

    /** "State Bank of India 6337" -> "SBI". Google Pay writes the bank's full name; Paishe's other screens use short names. */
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

  /** Payments already in Paishe that a statement row could be (near its dates, or carrying one of its refs / ids). */
  fun known(rows: List<StatementRow>): List<KnownTx> {
    if (rows.isEmpty()) return emptyList()
    val day = 24 * 60 * 60 * 1000L
    val from = rows.minOf { it.time } - day
    val to = rows.maxOf { it.time } + day
    val refs = rows.mapNotNull { it.utr?.trim()?.ifEmpty { null } }.distinct()
    val ids = rows.mapNotNull { it.txnId?.trim()?.ifEmpty { null } }.distinct()
    val out = LinkedHashMap<Long, KnownTx>()
    fun add(r: Map<String, Any?>) {
      val id = r.l("id")!!
      out[id] = KnownTx(
        id = id,
        type = TxType.valueOf(r.s("type")!!),
        amountPaise = r.l("amount_paise")!!,
        time = r.l("occurred_at")!!,
        upiRef = r.s("upi_ref"),
        txnId = r.s("txn_id"),
        merchant = r.s("merchant"),
        accountLast4 = r.s("account_last4"),
        // A payment saved from the popup / edit screen may have a name he typed: never fill over it.
        editedByHand = if ((r.l("user_edited") ?: 0L) == 1L) setOf("merchant") else emptySet(),
      )
    }
    val cols = "id,type,amount_paise,occurred_at,upi_ref,txn_id,merchant,account_last4,user_edited"
    db.query("SELECT $cols FROM transactions WHERE occurred_at BETWEEN ? AND ?", from, to).forEach(::add)
    // refs and ids match at any date (SQLite allows up to 999 parameters: go in chunks)
    for (chunk in refs.chunked(400)) {
      db.query("SELECT $cols FROM transactions WHERE upi_ref IN (${chunk.joinToString(",") { "?" }})", *chunk.toTypedArray()).forEach(::add)
    }
    for (chunk in ids.chunked(400)) {
      db.query("SELECT $cols FROM transactions WHERE txn_id IN (${chunk.joinToString(",") { "?" }})", *chunk.toTypedArray()).forEach(::add)
    }
    return out.values.toList()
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

  private fun ownNames(): List<String> {
    val json = db.one("SELECT value FROM settings WHERE key='own_names'")?.s("value") ?: return emptyList()
    return Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(json).map { it.groupValues[1] }.toList()
  }

  private fun selfCategory(kind: String): Long? =
    db.one("SELECT id FROM categories WHERE kind=? AND role='SELF_TRANSFER' LIMIT 1", kind)?.l("id")

  /**
   * Saves the import. [addPossible] = line numbers of "Possible duplicate" rows he chose to add anyway.
   * Matches are worked out again inside the transaction, so nothing changed since the preview can be added twice.
   */
  fun commit(read: StatementRead, addPossible: Set<Int>, backupPath: String?): StatementCommit = db.tx {
    val matches = StatementMatch.matchAll(read.rows, known(read.rows), dayOf)
    val now = clock()
    val ok = read.rows.filter { it.status == RowStatus.SUCCESS }
    val importId = db.insert(
      "INSERT INTO statement_imports(app,status,imported_at,from_time,to_time,found,failed_count,unrec_count,backup_path) " +
        "VALUES(?,'IMPORTED',?,?,?,?,?,?,?)",
      read.app.name, now, ok.minOfOrNull { it.time }, ok.maxOfOrNull { it.time }, read.rows.size,
      matches.count { it is RowMatch.Failed }, read.issues.size, backupPath,
    )
    val own = ownNames()
    var added = 0
    var possibleAdded = 0
    var possibleSkipped = 0
    var filled = 0
    var already = 0
    for (m in matches) {
      when (m) {
        is RowMatch.New -> { insert(importId, m.row, own, now); added++ }
        is RowMatch.Possible ->
          if (m.row.lineNo in addPossible) { insert(importId, m.row, own, now); possibleAdded++ } else possibleSkipped++
        is RowMatch.Same -> {
          already++
          if (fill(importId, m.txId, m.row, m.fills)) filled++
        }
        is RowMatch.Failed, is RowMatch.RepeatInFile -> {}
      }
    }
    db.exec(
      "UPDATE statement_imports SET new_count=?, already_count=?, filled_count=?, possible_added=?, possible_skipped=? WHERE id=?",
      added + possibleAdded, already, filled, possibleAdded, possibleSkipped, importId,
    )
    StatementCommit(importId, added + possibleAdded, filled, already, possibleAdded)
  }

  private fun insert(importId: Long, r: StatementRow, own: List<String>, now: Long) {
    val bank = bankFor(r)
    val name = Names.clean(r.name) ?: Names.unknown(bank)
    val nameKey = Names.key(name)
    val kind = HistoryStore.kindFor(r.type)
    var role: String? = if (r.type == TxType.REFUND) Roles.REFUND else null
    var catId: Long? = null
    if (OwnNames.matches(r.name, own)) {
      role = Roles.SELF_TRANSFER
      catId = selfCategory(kind)
    }
    if (catId == null) catId = history.ruleCategory(nameKey, kind)
    db.insert(
      "INSERT INTO transactions(type,amount_paise,merchant,account_last4,upi_ref,raw_text,source,sender,occurred_at,created_at,updated_at," +
        "category_id,status,suggested_role,reminded,merchant_raw,name_key,bank,user_edited,category_by,txn_id,stmt_import_id) " +
        "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,'IMPORTED',?,1,?,?,?,0,?,?,?)",
      r.type.name, r.amountPaise, name, r.accountLast4, r.utr, r.raw, SOURCE, appName(r.app), r.time, now, now,
      catId, role, r.name, nameKey, bank, if (catId != null) "RULE" else null, r.txnId, importId,
    )
  }

  /** Writes only the missing details, and remembers the old value for Undo. */
  private fun fill(importId: Long, txId: Long, row: StatementRow, fills: Map<String, String>): Boolean {
    if (fills.isEmpty()) return false
    val cur = db.one("SELECT merchant, merchant_raw, name_key, upi_ref, account_last4, txn_id FROM transactions WHERE id=?", txId) ?: return false
    var any = false
    fun set(col: String, value: String?) {
      if (value == null || value == cur.s(col)) return
      db.exec("INSERT INTO statement_fills(import_id,tx_id,field,old_value,new_value) VALUES(?,?,?,?,?)", importId, txId, col, cur.s(col), value)
      db.exec("UPDATE transactions SET $col=? WHERE id=?", value, txId)
      any = true
    }
    fills["merchant"]?.let { raw ->
      val clean = Names.clean(raw)
      if (clean != null) {
        set("merchant", clean)
        set("name_key", Names.key(clean))
        if (cur.s("merchant_raw").isNullOrBlank()) set("merchant_raw", raw)
      }
    }
    set("upi_ref", fills["upi_ref"])
    set("account_last4", fills["account_last4"])
    set("txn_id", fills["txn_id"])
    return any
  }

  /** Removes the payments this import added (except ones edited by hand) and puts back details it filled in. */
  fun undo(importId: Long): StatementUndo = db.tx {
    val imp = db.one("SELECT status FROM statement_imports WHERE id=?", importId) ?: error("No such import")
    check(imp.s("status") == "IMPORTED") { "Only a finished import can be undone" }
    val removed = db.update("DELETE FROM transactions WHERE stmt_import_id=? AND user_edited=0", importId)
    val kept = (db.long("SELECT COUNT(*) FROM transactions WHERE stmt_import_id=?", importId) ?: 0).toInt()
    var restored = 0
    for (f in db.query("SELECT * FROM statement_fills WHERE import_id=? ORDER BY id DESC", importId)) {
      val col = f.s("field")!!
      require(col in setOf("merchant", "merchant_raw", "name_key", "upi_ref", "account_last4", "txn_id"))
      // only if nothing changed it since (a hand edit wins)
      restored += db.update(
        "UPDATE transactions SET $col=? WHERE id=? AND $col IS ? AND user_edited=0",
        f.s("old_value"), f.l("tx_id"), f.s("new_value"),
      )
    }
    db.exec("UPDATE statement_imports SET status='UNDONE', undone_at=?, kept_count=? WHERE id=?", clock(), kept, importId)
    StatementUndo(removed, kept, restored)
  }
}

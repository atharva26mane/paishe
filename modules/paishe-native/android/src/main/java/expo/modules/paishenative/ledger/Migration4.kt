package expo.modules.paishenative.ledger

import expo.modules.paishenative.history.SqlDb
import expo.modules.paishenative.history.l
import expo.modules.paishenative.history.long
import expo.modules.paishenative.history.one
import expo.modules.paishenative.history.s
import expo.modules.paishenative.logic.ParsedTx
import expo.modules.paishenative.logic.Sources
import expo.modules.paishenative.logic.TxParser

/**
 * Brings payments saved before version 4 into the evidence model, then looks for old duplicates.
 * Only pairs with the same ref number are joined (and that can be undone); every other possible pair
 * goes to Needs review. Nothing is deleted. The app copies the database file before this runs.
 */
object Migration4 {
  private val APPENDED = Regex("^\\[(SMS|NOTIFICATION)] ")
  private const val STATEMENT = Ledger.STATEMENT

  fun run(db: SqlDb) {
    val ledger = Ledger(db)
    backfill(db)
    statementLines(db)
    joinSameRef(db, ledger)
    askAboutTheRest(db, ledger)
    ledger.recompute()
  }

  private fun backfill(db: SqlDb) {
    val now = System.currentTimeMillis()
    for (t in db.query("SELECT * FROM transactions ORDER BY id")) {
      val id = t.l("id")!!
      val source = t.s("source") ?: Sources.SMS
      val at = t.l("occurred_at")!!
      val scanned = t["import_id"] != null
      // he may have changed the time in the edit screen (which also dropped the seconds), so for a
      // live alert go by when it was saved
      val edited = t.l("user_edited") == 1L
      val live = !scanned && t["stmt_import_id"] == null && (source == Sources.SMS || source == Sources.NOTIFICATION)
      val received = if (edited && live) t.l("created_at") ?: at else at
      // old joins kept the second text in raw_text, after "---"
      val parts = (t.s("raw_text") ?: "").split("\n---\n").filter { it.isNotBlank() }.ifEmpty { listOf("") }
      for ((i, part) in parts.withIndex()) {
        val tag = APPENDED.find(part)
        val text = if (tag != null) part.substring(tag.range.last + 1) else part
        val partSource = tag?.groupValues?.get(1) ?: source
        val sender = if (partSource == source) t.s("sender") else null
        val key = when (partSource) {
          Sources.SMS -> if (sender != null) Ledger.sourceKey(partSource, sender) else "SMS:${t.s("bank") ?: "?"}"
          else -> Ledger.sourceKey(partSource, sender)
        }
        val alert = partSource == Sources.SMS || partSource == Sources.NOTIFICATION
        // one odd old message must not stop the whole upgrade
        val p: ParsedTx? = if (alert && text.isNotBlank()) runCatching { TxParser.parse(text, sender, partSource, received) }.getOrNull() else null
        val first = i == 0
        db.insert(
          "INSERT INTO evidence(tx_id,source_key,source,sender,raw_text,text_hash,received_at,sent_at,type,amount_paise,name," +
            "account_last4,upi_ref,app_txn_id,msg_date,decision,reason,import_id,stmt_import_id,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'LEGACY',?,?,?,?)",
          id, key, partSource, sender, text, Ledger.textHash(text), received,
          // the live receiver saved the network's time stamp, a statement line has its own; imported
          // rows saved the inbox time
          if (!edited && first && (partSource == STATEMENT || partSource == Sources.SMS && !scanned)) at else null,
          p?.type?.name ?: t.s("type"), p?.amountPaise ?: t.l("amount_paise"), p?.merchantOrPerson ?: t.s("merchant"),
          p?.accountLast4 ?: t.s("account_last4"),
          // refs stored by the old reader can be phone or mandate numbers, so read the text again
          Ledger.normRef(if (alert) p?.upiRef else t.s("upi_ref")), Ledger.normRef(if (alert) p?.appTxnId else t.s("txn_id")),
          p?.msgDate, "saved by an earlier version",
          // a live alert joined to an imported payment is not part of the import
          if (tag == null) t.l("import_id") else null, if (tag == null) t.l("stmt_import_id") else null, t.l("created_at") ?: now,
        )
      }
    }
    for (u in db.query("SELECT * FROM unrecognized")) {
      val text = u.s("raw_text") ?: ""
      val source = u.s("source") ?: Sources.SMS
      db.insert(
        "INSERT INTO evidence(tx_id,source_key,source,sender,raw_text,text_hash,received_at,sent_at,decision,reason,unrec_id,import_id,created_at) " +
          "VALUES(?,?,?,?,?,?,?,?,'UNRECOGNIZED',?,?,?,?)",
        null, Ledger.sourceKey(source, u.s("sender")), source, u.s("sender"), text, Ledger.textHash(text), u.l("received_at") ?: now,
        if (source == Sources.SMS && u["import_id"] == null) u.l("received_at") else null,
        "saved by an earlier version", u.l("id"), u.l("import_id"), now,
      )
    }
  }

  /**
   * Statement lines that were matched to a payment already saved left only the details they filled in.
   * Kept as evidence, so importing the same statement again finds its payments.
   */
  private fun statementLines(db: SqlDb) {
    val fills = db.query(
      "SELECT f.import_id AS import_id, f.tx_id AS tx_id, f.field AS field, f.new_value AS v, i.app AS app, i.imported_at AS at FROM statement_fills f " +
        "JOIN statement_imports i ON i.id=f.import_id WHERE i.status='IMPORTED' ORDER BY f.id",
    )
    for ((key, rows) in fills.groupBy { it.l("import_id")!! to it.l("tx_id")!! }) {
      val e = db.one("SELECT received_at, type, amount_paise FROM evidence WHERE tx_id=? ORDER BY id LIMIT 1", key.second) ?: continue
      val app = if (rows[0].s("app") == "PHONEPE") "PhonePe" else "Google Pay"
      fun filled(field: String) = rows.lastOrNull { it.s("field") == field }?.s("v")
      db.insert(
        "INSERT INTO evidence(tx_id,source_key,source,sender,received_at,type,amount_paise,name,account_last4,upi_ref,app_txn_id," +
          "decision,reason,stmt_import_id,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,'LEGACY',?,?,?)",
        key.second, Ledger.sourceKey(STATEMENT, app), STATEMENT, app, e.l("received_at"), e.s("type"), e.l("amount_paise"), filled("merchant"),
        filled("account_last4"), Ledger.normRef(filled("upi_ref")), Ledger.normRef(filled("txn_id")), "details filled in by a statement", key.first,
        rows[0].l("at"),
      )
    }
  }

  private fun joinSameRef(db: SqlDb, ledger: Ledger) {
    val groups = db.query(
      "SELECT upi_ref, amount_paise, type FROM evidence WHERE upi_ref IS NOT NULL AND tx_id IS NOT NULL " +
        "GROUP BY upi_ref, amount_paise, type HAVING COUNT(DISTINCT tx_id) > 1",
    )
    for (g in groups) {
      val ids = db.query(
        "SELECT DISTINCT tx_id FROM evidence WHERE upi_ref=? AND amount_paise=? AND type=? AND tx_id IS NOT NULL ORDER BY tx_id",
        g.s("upi_ref"), g.l("amount_paise"), g.s("type"),
      ).map { it.l("tx_id")!! }
      var kept = ledger.current(ids[0])
      for (id in ids.drop(1)) {
        val other = ledger.current(id)
        // two he filled in differently are asked about, not joined
        if (other != kept && ledger.compatible(kept, other)) kept = ledger.joins.joinProven(kept, other, "OLD_SAME_REF")
      }
    }
  }

  private fun askAboutTheRest(db: SqlDb, ledger: Ledger) {
    val rows = db.query(
      "SELECT e.id AS id, e.tx_id AS tx_id FROM evidence e JOIN transactions t ON t.id=e.tx_id " +
        "WHERE t.merged_into IS NULL AND e.amount_paise IS NOT NULL AND e.type IS NOT NULL ORDER BY e.tx_id, e.id",
    )
    for (r in rows) {
      val tx = r.l("tx_id")!!
      // each pair once: look only at older payments
      for (other in ledger.candidates(tx, r.l("id")!!)) {
        if (other < tx) ledger.pair(other, tx)
      }
    }
  }
}

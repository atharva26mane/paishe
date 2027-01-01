package expo.modules.paishenative.ledger

import expo.modules.paishenative.history.SqlDb
import expo.modules.paishenative.history.l
import expo.modules.paishenative.history.long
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

  fun run(db: SqlDb) {
    val ledger = Ledger(db)
    backfill(db, ledger)
    joinSameRef(db, ledger)
    askAboutTheRest(db, ledger)
    ledger.recompute()
  }

  private fun backfill(db: SqlDb, ledger: Ledger) {
    val now = System.currentTimeMillis()
    for (t in db.query("SELECT * FROM transactions ORDER BY id")) {
      val id = t.l("id")!!
      val source = t.s("source") ?: Sources.SMS
      val at = t.l("occurred_at")!!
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
        val p: ParsedTx? = if (alert && text.isNotBlank()) TxParser.parse(text, sender, partSource, at) else null
        val first = i == 0
        db.insert(
          "INSERT INTO evidence(tx_id,source_key,source,sender,raw_text,text_hash,received_at,sent_at,type,amount_paise,name," +
            "account_last4,upi_ref,app_txn_id,msg_date,decision,reason,import_id,stmt_import_id,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'LEGACY',?,?,?,?)",
          id, key, partSource, sender, text, Ledger.textHash(text), at,
          // the live receiver saved the network's time stamp; imported rows saved the inbox time
          if (partSource == Sources.SMS && t["import_id"] == null && first) at else null,
          p?.type?.name ?: t.s("type"), p?.amountPaise ?: t.l("amount_paise"), p?.merchantOrPerson ?: t.s("merchant"),
          p?.accountLast4 ?: t.s("account_last4"),
          // refs stored by the old reader can be phone or mandate numbers, so read the text again
          Ledger.normRef(if (alert) p?.upiRef else t.s("upi_ref")), Ledger.normRef(p?.appTxnId ?: if (first) t.s("txn_id") else null),
          p?.msgDate, "saved by an earlier version", t.l("import_id"), t.l("stmt_import_id"), t.l("created_at") ?: now,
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

  private fun joinSameRef(db: SqlDb, ledger: Ledger) {
    val groups = db.query(
      "SELECT upi_ref, amount_paise, type FROM evidence WHERE upi_ref IS NOT NULL AND tx_id IS NOT NULL " +
        "GROUP BY upi_ref, amount_paise, type HAVING COUNT(DISTINCT tx_id) > 1",
    )
    for (g in groups) {
      val ids = db.query(
        "SELECT DISTINCT tx_id FROM evidence WHERE upi_ref=? AND amount_paise=? AND type=? AND tx_id IS NOT NULL ORDER BY tx_id",
        g.s("upi_ref"), g.l("amount_paise"), g.s("type"),
      ).map { ledger.current(it.l("tx_id")!!) }.distinct()
      if (ids.size < 2) continue
      // keep the one he answered, then the oldest
      val keep = ids.minByOrNull {
        val done = db.long("SELECT CASE WHEN status='DONE' THEN 0 ELSE 1 END FROM transactions WHERE id=?", it) ?: 1
        done * 1_000_000_000L + it
      }!!
      for (drop in ids) if (drop != keep && ledger.compatible(keep, drop)) ledger.joins.merge(keep, drop, "OLD_SAME_REF", null)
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

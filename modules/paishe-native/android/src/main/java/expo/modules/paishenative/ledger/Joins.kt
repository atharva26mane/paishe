package expo.modules.paishenative.ledger

import expo.modules.paishenative.history.SqlDb
import expo.modules.paishenative.history.l
import expo.modules.paishenative.history.long
import expo.modules.paishenative.history.one
import expo.modules.paishenative.history.s
import expo.modules.paishenative.logic.Names
import expo.modules.paishenative.logic.ParsedTx
import expo.modules.paishenative.logic.TxType

/** Changes rows and remembers exactly what they were, so [Joins.undo] can put them back. */
internal class Recorder(private val db: SqlDb, val joinId: Long) {
  fun set(table: String, rowId: Long, col: String, value: Any?) {
    val old = db.one("SELECT $col AS v FROM $table WHERE rowid=?", rowId) ?: return
    if (old["v"] == value) return
    db.exec(
      "INSERT INTO join_changes(join_id,tbl,row_id,op,col,old_value,new_value) VALUES(?,?,?,'SET',?,?,?)",
      joinId, table, rowId, col, old["v"], value,
    )
    db.exec("UPDATE $table SET $col=? WHERE rowid=?", value, rowId)
  }

  fun delete(table: String, rowId: Long) {
    val row = db.one("SELECT * FROM $table WHERE rowid=?", rowId) ?: return
    for ((col, v) in row) {
      db.exec("INSERT INTO join_changes(join_id,tbl,row_id,op,col,old_value) VALUES(?,?,?,'DEL',?,?)", joinId, table, rowId, col, v)
    }
    db.exec("DELETE FROM $table WHERE rowid=?", rowId)
  }
}

/** Joining two payments he says are one, and taking joins apart. Nothing is ever deleted for good. */
internal class Joins(private val ledger: Ledger) {
  private val db get() = ledger.db

  fun decide(x: Long, y: Long, same: Boolean, keepId: Long?): Decided = db.tx {
    val a = minOf(x, y)
    val b = maxOf(x, y)
    val pair = db.one("SELECT id FROM pairs WHERE tx_a=? AND tx_b=? AND status='OPEN'", a, b)?.l("id") ?: return@tx Decided.Gone
    val ta = tx(a)
    val tb = tx(b)
    if (ta == null || tb == null || ta["merged_into"] != null || tb["merged_into"] != null) return@tx Decided.Gone
    if (!same) {
      val waiting = listOf(a, b).filter { held(it) }
      db.exec("UPDATE pairs SET status='DIFFERENT', decided_at=? WHERE id=?", ledger.clock(), pair)
      ledger.recompute()
      return@tx Decided.Different(waiting.filter { !held(it) })
    }
    val deleted = listOf(ta, tb).firstOrNull { it["deleted_at"] != null }?.l("id")
    val clash = if (deleted != null) emptyList() else conflicts(ta, tb)
    if (clash.isNotEmpty() && keepId != a && keepId != b) return@tx Decided.Conflict(clash)
    // a deleted payment stays deleted; otherwise his pick, then the one he answered, then the older
    val keep = deleted
      ?: keepId?.takeIf { it == a || it == b }
      ?: listOf(ta, tb).sortedWith(compareBy({ if (it.s("status") == "DONE") 0 else 1 }, { it.l("held") }, { it.l("id") })).first().l("id")!!
    val drop = if (keep == a) b else a
    val join = merge(keep, drop, "YOU", pair)
    ledger.recompute()
    Decided.Joined(keep, drop, join)
  }

  /** Details both have and that disagree. A name written two ways is not a disagreement. */
  private fun conflicts(a: Map<String, Any?>, b: Map<String, Any?>): List<String> {
    val out = mutableListOf<String>()
    fun differ(col: String, label: String) {
      val x = a[col]
      val y = b[col]
      if (x != null && y != null && x != y) out.add(label)
    }
    differ("category_id", "category")
    differ("need_want", "Need / Want")
    differ("note", "note")
    differ("type", "type")
    val sa = splits(a.l("id")!!)
    val sb = splits(b.l("id")!!)
    if (sa.isNotEmpty() && sb.isNotEmpty() && sa != sb) out.add("split")
    return out
  }

  private fun splits(txId: Long): List<Pair<String, Long>> =
    db.query("SELECT friend, amount_paise FROM owed WHERE origin_tx_id=? ORDER BY friend, amount_paise", txId)
      .map { it.s("friend")!!.lowercase() to it.l("amount_paise")!! }

  private fun tx(id: Long) = db.one("SELECT * FROM transactions WHERE id=?", id)

  private fun held(id: Long) = db.long("SELECT held FROM transactions WHERE id=?", id) == 1L

  /** Moves everything of [drop] under [keep]. Only empty fields of [keep] are filled. */
  fun merge(keep: Long, drop: Long, how: String, pairId: Long?): Long = db.tx {
    val k = tx(keep)!!
    val d = tx(drop)!!
    val join = db.insert("INSERT INTO joins(keep_id,drop_id,how,created_at) VALUES(?,?,?,?)", keep, drop, how, ledger.clock())
    val rec = Recorder(db, join)
    val deleted = k["deleted_at"] != null

    if (!deleted) {
      if (Ledger.isPoorName(k.s("merchant")) && d.s("merchant") != null && (k.s("merchant") == null || !Ledger.isPoorName(d.s("merchant"))) && k.l("user_edited") != 1L) {
        rec.set("transactions", keep, "merchant", d.s("merchant"))
        rec.set("transactions", keep, "name_key", Names.key(Names.clean(d.s("merchant")) ?: d.s("merchant")))
        if (k["merchant_raw"] == null) rec.set("transactions", keep, "merchant_raw", d["merchant_raw"])
      }
      for (col in listOf("account_last4", "upi_ref", "txn_id", "balance_after_paise", "need_want", "note", "suggested_role")) {
        if (k[col] == null && d[col] != null) rec.set("transactions", keep, col, d[col])
      }
      if (k["category_id"] == null && d["category_id"] != null) {
        rec.set("transactions", keep, "category_id", d["category_id"])
        rec.set("transactions", keep, "category_by", d["category_by"])
      }
      if (d.s("status") == "DONE" && k.s("status") != "DONE") rec.set("transactions", keep, "status", "DONE")
      if (d.l("user_edited") == 1L) rec.set("transactions", keep, "user_edited", 1L)
    }
    moveMoneyOwed(rec, keep, drop, deleted)

    for (t in listOf("evidence", "unrecognized", "scanned_sms", "statement_fills")) {
      for (r in db.query("SELECT rowid AS r FROM $t WHERE tx_id=?", drop)) rec.set(t, r.l("r")!!, "tx_id", keep)
    }
    for (f in db.query("SELECT id, kind FROM flags WHERE tx_id=? AND status='OPEN'", drop)) rec.set("flags", f.l("id")!!, "status", "DONE")
    rec.set("transactions", drop, "merged_into", keep)

    if (pairId != null) {
      rec.set("pairs", pairId, "status", "SAME")
      rec.set("pairs", pairId, "decided_at", ledger.clock())
    }
    // other open questions about the joined payment now ask about the one that is left
    for (p in db.query("SELECT id, tx_a, tx_b FROM pairs WHERE status='OPEN' AND (tx_a=? OR tx_b=?)", drop, drop)) {
      val other = if (p.l("tx_a") == drop) p.l("tx_b")!! else p.l("tx_a")!!
      val exists = db.long("SELECT COUNT(*) FROM pairs WHERE tx_a=? AND tx_b=?", minOf(other, keep), maxOf(other, keep))!! > 0
      if (exists || other == keep || !ledger.compatible(keep, other) || ledger.sources(other).any { it in ledger.sources(keep) }) {
        rec.set("pairs", p.l("id")!!, "status", "CLOSED")
      } else {
        rec.set("pairs", p.l("id")!!, "tx_a", minOf(other, keep))
        rec.set("pairs", p.l("id")!!, "tx_b", maxOf(other, keep))
      }
    }
    join
  }

  /** A split or a repayment must count once after the join. */
  private fun moveMoneyOwed(rec: Recorder, keep: Long, drop: Long, keepDeleted: Boolean) {
    val keepHas = db.long("SELECT COUNT(*) FROM owed WHERE origin_tx_id=?", keep)!! > 0
    for (o in db.query("SELECT id, friend, paid_paise FROM owed WHERE origin_tx_id=?", drop)) {
      val id = o.l("id")!!
      if (!keepHas && !keepDeleted) {
        rec.set("owed", id, "origin_tx_id", keep)
        continue
      }
      // the kept payment has its own split: repayments move to it, the second copy goes
      for (pay in db.query("SELECT id, amount_paise FROM owed_payments WHERE owed_id=?", id)) {
        val target = db.one("SELECT id, amount_paise, paid_paise FROM owed WHERE origin_tx_id=? AND friend=? COLLATE NOCASE", keep, o.s("friend"))
        if (target == null) {
          rec.delete("owed_payments", pay.l("id")!!)
        } else {
          val paid = minOf(target.l("amount_paise")!!, target.l("paid_paise")!! + pay.l("amount_paise")!!)
          rec.set("owed", target.l("id")!!, "paid_paise", paid)
          rec.set("owed", target.l("id")!!, "settled_at", if (paid >= target.l("amount_paise")!!) ledger.clock() else null)
          rec.set("owed_payments", pay.l("id")!!, "owed_id", target.l("id")!!)
        }
      }
      rec.delete("owed", id)
    }
    // repayments made BY these two payments
    val keepSettles = db.long("SELECT COUNT(*) FROM owed_payments WHERE tx_id=?", keep)!! > 0
    for (pay in db.query("SELECT id, owed_id, amount_paise FROM owed_payments WHERE tx_id=?", drop)) {
      if (!keepSettles && !keepDeleted) {
        rec.set("owed_payments", pay.l("id")!!, "tx_id", keep)
      } else {
        val row = db.one("SELECT paid_paise FROM owed WHERE id=?", pay.l("owed_id"))
        if (row != null) {
          rec.set("owed", pay.l("owed_id")!!, "paid_paise", maxOf(0L, row.l("paid_paise")!! - pay.l("amount_paise")!!))
          rec.set("owed", pay.l("owed_id")!!, "settled_at", null)
        }
        rec.delete("owed_payments", pay.l("id")!!)
      }
    }
  }

  /** Puts back every value the join changed (a value edited since then is left alone). */
  fun undo(joinId: Long): Boolean = db.tx {
    val j = db.one("SELECT * FROM joins WHERE id=? AND undone_at IS NULL", joinId) ?: return@tx false
    val changes = db.query("SELECT * FROM join_changes WHERE join_id=? ORDER BY id DESC", joinId)
    // deleted rows first, whole
    val deleted = changes.filter { it.s("op") == "DEL" }.groupBy { it.s("tbl")!! to it.l("row_id")!! }
    for ((key, cols) in deleted) {
      db.exec(
        "INSERT INTO ${key.first}(${cols.joinToString(",") { it.s("col")!! }}) VALUES(${cols.joinToString(",") { "?" }})",
        *cols.map { it["old_value"] }.toTypedArray(),
      )
    }
    for (c in changes.filter { it.s("op") == "SET" }) {
      db.exec(
        "UPDATE ${c.s("tbl")} SET ${c.s("col")}=? WHERE rowid=? AND ${c.s("col")} IS ?",
        c["old_value"], c.l("row_id"), c["new_value"],
      )
    }
    db.exec("UPDATE joins SET undone_at=? WHERE id=?", ledger.clock(), j.l("id"))
    ledger.recompute()
    true
  }

  /** An alert joined by its number becomes its own payment, and the two are never asked about again. */
  fun separate(evidenceId: Long): Long? = db.tx {
    val e = db.one("SELECT * FROM evidence WHERE id=?", evidenceId) ?: return@tx null
    val from = e.l("tx_id") ?: return@tx null
    if (db.long("SELECT COUNT(*) FROM evidence WHERE tx_id=? AND id<>?", from, evidenceId) == 0L) return@tx null
    for (j in db.query("SELECT id FROM joins WHERE evidence_id=? AND undone_at IS NULL ORDER BY id DESC", evidenceId)) undo(j.l("id")!!)
    val source = e.s("source")!!
    val p = ParsedTx(
      type = TxType.valueOf(e.s("type") ?: return@tx null), amountPaise = e.l("amount_paise")!!, merchantOrPerson = e.s("name"),
      accountLast4 = e.s("account_last4"), upiRef = e.s("upi_ref"), balanceAfterPaise = null, rawText = e.s("raw_text") ?: "",
      source = source, sender = if (source == Ledger.STATEMENT) null else e.s("sender"), time = e.l("received_at")!!,
      appTxnId = e.s("app_txn_id"), msgDate = e.l("msg_date"),
    )
    val id = ledger.insert(evidenceId, p, false)
    db.exec("UPDATE evidence SET tx_id=?, decision='NEW', reason='you said this is a different payment' WHERE id=?", id, evidenceId)
    ledger.pair(from, id)
    db.exec("UPDATE pairs SET status='DIFFERENT', decided_at=? WHERE tx_a=? AND tx_b=?", ledger.clock(), minOf(from, id), maxOf(from, id))
    ledger.recompute()
    id
  }
}

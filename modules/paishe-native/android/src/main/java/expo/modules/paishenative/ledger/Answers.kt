package expo.modules.paishenative.ledger

import expo.modules.paishenative.history.l
import expo.modules.paishenative.history.long
import expo.modules.paishenative.history.one
import expo.modules.paishenative.history.s
import expo.modules.paishenative.logic.Names
import expo.modules.paishenative.logic.ParsedTx
import expo.modules.paishenative.logic.Roles
import expo.modules.paishenative.logic.TxType

/** His answers, cash entries and deletes, with money owed kept right. */
class Answers(private val ledger: Ledger) {
  private val db get() = ledger.db

  private data class Cat(val kind: String, val role: String?, val skip: Boolean)

  private fun category(id: Long?): Cat? = if (id == null) null else
    db.one("SELECT kind, role, skip_totals FROM categories WHERE id=?", id)?.let { Cat(it.s("kind")!!, it.s("role"), it.l("skip_totals") == 1L) }

  fun isComplete(type: TxType, categoryId: Long?, needWant: String?): Boolean {
    val cat = category(categoryId) ?: return false
    return if (type == TxType.DEBIT) cat.kind == "CATEGORY" && (needWant != null || cat.skip) else cat.kind == "SOURCE"
  }

  /**
   * Save the user's answer. Saving the same payment again is safe. Returns false (and changes
   * nothing) if the payment was deleted meanwhile.
   */
  fun save(txId: Long, a: Answer, now: Long): Boolean = db.tx {
    val id = ledger.current(txId)
    val old = db.one("SELECT * FROM transactions WHERE id=? AND deleted_at IS NULL", id) ?: return@tx false
    val cat = category(a.categoryId)
    val complete = isComplete(a.type, a.categoryId, a.needWant)
    db.exec(
      "UPDATE transactions SET type=?, amount_paise=?, category_id=?, need_want=?, note=?, status=?, updated_at=?, user_edited=1, category_by=? WHERE id=?",
      a.type.name, a.amountPaise, a.categoryId, if (a.type == TxType.DEBIT) a.needWant else null, a.note,
      // imported (old SMS / statement) payments never move into Pending
      if (complete) "DONE" else if (old.s("status") == "IMPORTED") "IMPORTED" else "PENDING",
      now, if (a.categoryId != null) "HAND" else null, id,
    )
    if (a.updateDetails) {
      db.exec("UPDATE transactions SET name_key=?, merchant=? WHERE id=?", Names.key(Names.clean(a.merchant) ?: a.merchant), a.merchant, id)
      if (a.occurredAt != null) db.exec("UPDATE transactions SET occurred_at=? WHERE id=?", a.occurredAt, id)
      // a cash entry's own details are the only "alert" it has
      db.exec("UPDATE evidence SET name=?, received_at=COALESCE(?, received_at) WHERE tx_id=? AND source='MANUAL'", a.merchant, a.occurredAt, id)
    }
    db.exec("UPDATE evidence SET amount_paise=?, type=? WHERE tx_id=? AND source='MANUAL'", a.amountPaise, a.type.name, id)
    saveSplits(id, a, now)
    saveSettlement(id, old, a, cat, now)
    ledger.recompute()
    true
  }

  /** He types a missing name in Needs review. Nothing else about the payment changes. */
  fun setName(txId: Long, name: String): Boolean = db.tx {
    val id = ledger.current(txId)
    db.one("SELECT id FROM transactions WHERE id=? AND deleted_at IS NULL", id) ?: return@tx false
    db.exec(
      "UPDATE transactions SET merchant=?, name_key=?, user_edited=1, updated_at=? WHERE id=?",
      name, Names.key(Names.clean(name) ?: name), ledger.clock(), id,
    )
    true
  }

  private data class Due(val id: Long, val friend: String, val amount: Long, val paid: Long)

  /** Friends owe me their share (debits only). What they already paid back stays paid. */
  private fun saveSplits(txId: Long, a: Answer, now: Long) {
    val wanted = LinkedHashMap<String, Split>()
    if (a.type == TxType.DEBIT) {
      for (s in a.splits) {
        val k = s.friend.lowercase()
        wanted[k] = Split(wanted[k]?.friend ?: s.friend, (wanted[k]?.amountPaise ?: 0) + s.amountPaise)
      }
    }
    val rows = db.query("SELECT id, friend, amount_paise, paid_paise FROM owed WHERE origin_tx_id=? AND direction='THEY_OWE' ORDER BY id", txId)
      .map { Due(it.l("id")!!, it.s("friend")!!, it.l("amount_paise")!!, it.l("paid_paise")!!) }
    for (r in rows.filter { it.paid == 0L }) db.exec("DELETE FROM owed WHERE id=?", r.id)
    val paid = rows.filter { it.paid > 0 }.toMutableList()

    // one partly repaid friend gone and one new name: he fixed the spelling
    val missing = paid.filter { it.friend.lowercase() !in wanted }
    val added = wanted.keys.filter { k -> rows.none { it.friend.lowercase() == k } }
    if (missing.size == 1 && added.size == 1) {
      db.exec("UPDATE owed SET friend=? WHERE id=?", wanted[added[0]]!!.friend, missing[0].id)
      paid[paid.indexOf(missing[0])] = missing[0].copy(friend = wanted[added[0]]!!.friend)
    }
    val done = HashSet<String>()
    for (r in paid) {
      val k = r.friend.lowercase()
      // never owe less than was already paid back; a removed share is just what was paid
      val amount = maxOf(r.paid, if (k in done) r.paid else wanted[k]?.amountPaise ?: r.paid)
      done.add(k)
      db.exec("UPDATE owed SET amount_paise=?, settled_at=? WHERE id=?", amount, if (r.paid >= amount) now else null, r.id)
    }
    // money is owed from the day it was paid, not the day it was typed in
    val paidOn = db.long("SELECT occurred_at FROM transactions WHERE id=?", txId) ?: now
    for ((k, s) in wanted) {
      if (k in done) continue
      db.exec(
        "INSERT INTO owed(direction,friend,amount_paise,paid_paise,note,created_at,origin_tx_id) VALUES('THEY_OWE',?,?,0,?,?,?)",
        s.friend, s.amountPaise, a.note, paidOn, txId,
      )
    }
  }

  /** "Friend paid back" / "Sent to friend": settles what is owed, and stays settled when re-saved. */
  private fun saveSettlement(txId: Long, old: Map<String, Any?>, a: Answer, cat: Cat?, now: Long) {
    val direction = when {
      cat == null -> null
      a.type != TxType.DEBIT && cat.role == Roles.FRIEND_PAID_BACK -> "THEY_OWE"
      a.type == TxType.DEBIT && cat.role == Roles.SENT_TO_FRIEND -> "I_OWE"
      else -> null
    }
    val before = db.one(
      "SELECT o.friend AS friend, o.direction AS direction FROM owed_payments p JOIN owed o ON o.id=p.owed_id WHERE p.tx_id=? ORDER BY p.id LIMIT 1",
      txId,
    )
    val friend = a.settleFriend ?: before?.takeIf { it.s("direction") == direction }?.s("friend")
    // nothing about the repayment changed: leave it exactly as it is
    if (before != null && direction == before.s("direction") && friend.equals(before.s("friend"), true) && old.l("amount_paise") == a.amountPaise) return
    undoSettlementsBy(txId)
    if (direction != null && friend != null) settle(direction, friend, a.amountPaise, txId, now)
  }

  private fun undoSettlementsBy(txId: Long) {
    for (p in db.query("SELECT owed_id, amount_paise FROM owed_payments WHERE tx_id=?", txId)) {
      db.exec("UPDATE owed SET paid_paise = MAX(0, paid_paise - ?), settled_at = NULL WHERE id=?", p.l("amount_paise"), p.l("owed_id"))
    }
    db.exec("DELETE FROM owed_payments WHERE tx_id=?", txId)
  }

  /**
   * Apply [amount] to the friend's open rows, oldest first. Returns how much was applied. A split of a
   * payment under review isn't in the sum he is shown, so it comes last.
   */
  fun settle(direction: String, friend: String, amount: Long, txId: Long?, now: Long): Long = db.tx {
    var left = amount
    val rows = db.query(
      "SELECT id, amount_paise, paid_paise FROM owed WHERE direction=? AND friend=? COLLATE NOCASE AND settled_at IS NULL " +
        "ORDER BY COALESCE((SELECT held FROM transactions t WHERE t.id=origin_tx_id),0), created_at, id",
      direction, friend,
    )
    for (r in rows) {
      if (left <= 0) break
      val due = r.l("amount_paise")!! - r.l("paid_paise")!!
      if (due <= 0) continue
      val pay = minOf(due, left)
      left -= pay
      val paid = r.l("paid_paise")!! + pay
      db.exec("UPDATE owed SET paid_paise=?, settled_at=? WHERE id=?", paid, if (paid >= r.l("amount_paise")!!) now else null, r.l("id"))
      db.exec("INSERT INTO owed_payments(owed_id,tx_id,amount_paise,created_at) VALUES(?,?,?,?)", r.l("id"), txId, pay, now)
    }
    amount - left
  }

  /** Cash or hand-typed payment, with its answer, in one step. */
  fun addManual(type: TxType, amountPaise: Long, merchant: String?, occurredAt: Long, answer: Answer?, now: Long): Long = db.tx {
    val ev = db.insert(
      "INSERT INTO evidence(source_key,source,sender,received_at,decision,created_at) VALUES('MANUAL','MANUAL','Cash/manual',?,'RAW',?)",
      occurredAt, now,
    )
    val p = ParsedTx(
      type = type, amountPaise = amountPaise, merchantOrPerson = merchant, accountLast4 = null, upiRef = null, balanceAfterPaise = null,
      rawText = "", source = "MANUAL", sender = "Cash/manual", time = occurredAt,
    )
    val out = ledger.place(ev, p, byHand = true)
    val id = out.txId!!
    db.exec("UPDATE transactions SET reminded=1, raw_text=NULL WHERE id=?", id)
    if (answer != null) save(id, answer, now) else ledger.recompute()
    id
  }

  /**
   * Removes a payment from everything he sees. The row and its alerts are kept, so the same alert
   * (or a late one) can't silently bring it back. Money owed linked to it goes with it.
   */
  fun delete(txId: Long): Boolean = db.tx {
    val id = ledger.current(txId)
    db.one("SELECT id FROM transactions WHERE id=? AND deleted_at IS NULL", id) ?: return@tx false
    undoSettlementsBy(id)
    db.exec("DELETE FROM owed_payments WHERE owed_id IN (SELECT id FROM owed WHERE origin_tx_id=?)", id)
    db.exec("DELETE FROM owed WHERE origin_tx_id=?", id)
    db.exec("UPDATE transactions SET deleted_at=?, updated_at=? WHERE id=?", ledger.clock(), ledger.clock(), id)
    // open questions about it are over: the other payment simply counts
    db.exec("UPDATE pairs SET status='CLOSED', decided_at=? WHERE status='OPEN' AND (tx_a=? OR tx_b=?)", ledger.clock(), id, id)
    db.exec("UPDATE flags SET status='DONE' WHERE tx_id=?", id)
    ledger.recompute()
    true
  }
}

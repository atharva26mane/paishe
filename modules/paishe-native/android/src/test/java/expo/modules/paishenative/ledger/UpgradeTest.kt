package expo.modules.paishenative.ledger

import expo.modules.paishenative.history.HistoryStore
import expo.modules.paishenative.history.JdbcSqlDb
import expo.modules.paishenative.history.Schema
import expo.modules.paishenative.history.SmsMsg
import expo.modules.paishenative.history.SqlDb
import expo.modules.paishenative.history.l
import expo.modules.paishenative.history.long
import expo.modules.paishenative.history.one
import expo.modules.paishenative.history.s
import expo.modules.paishenative.logic.Dedupe
import expo.modules.paishenative.logic.TxType
import expo.modules.paishenative.statement.logic.StatementApp
import expo.modules.paishenative.statement.logic.StatementRead
import expo.modules.paishenative.statement.logic.StatementRow
import expo.modules.paishenative.statement.logic.StatementStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Updating the app over a database an earlier version wrote. All data invented. */
class UpgradeTest {
  private val r1 = "700000000001"
  private val r2 = "700000000002"

  /** Writes a row the way version 3 did. */
  private fun SqlDb.old(vararg cols: Pair<String, Any?>): Long {
    val all = linkedMapOf<String, Any?>(
      "type" to "DEBIT", "amount_paise" to 4500L, "source" to "SMS", "sender" to "VM-SBIUPI", "occurred_at" to NOON,
      "created_at" to NOON, "updated_at" to NOON, "status" to "PENDING", "bank" to "SBI",
    ).apply { putAll(cols) }
    return insert("INSERT INTO transactions(${all.keys.joinToString(",")}) VALUES(${all.keys.joinToString(",") { "?" }})", *all.values.toTypedArray())
  }

  private fun upgrade(build: (SqlDb) -> Unit): World {
    val db = JdbcSqlDb.fresh(3)
    build(db)
    Schema.migrate(db, 3, 4)
    return World(db)
  }

  private val kept = listOf("categories", "owed", "owed_payments", "unrecognized", "settings", "reports", "imports", "scanned_sms", "name_rules", "statement_imports", "statement_fills")

  private fun fill(db: SqlDb) {
    val sms = sbi("45.00", "FAKE TEA", r1)
    // an app alert joined into the SMS by the old version, answered and split
    db.old("merchant" to "FAKE TEA", "upi_ref" to r1, "account_last4" to "1111", "status" to "DONE", "category_id" to 1L, "need_want" to "WANT", "note" to "chai",
      "user_edited" to 1L, "raw_text" to "$sms\n---\n[NOTIFICATION] ${paid("45", "Fake Tea")}")
    db.exec("INSERT INTO owed(direction,friend,amount_paise,paid_paise,created_at,origin_tx_id) VALUES('THEY_OWE','Fake Friend',2000,500,?,1)", NOON)
    db.exec("INSERT INTO owed_payments(owed_id,tx_id,amount_paise,created_at) VALUES(1,NULL,500,?)", NOON)
    // the main bug: the late app alert saved again
    db.old("raw_text" to sbi("99.00", "FAKE SHOP", r2), "amount_paise" to 9900L, "upi_ref" to r2, "merchant" to "FAKE SHOP", "occurred_at" to NOON + HOUR)
    db.old("raw_text" to paid("99", "Fake Shop"), "amount_paise" to 9900L, "source" to "NOTIFICATION", "sender" to GPAY, "bank" to "GPay", "occurred_at" to NOON + HOUR + 9 * MIN)
    // typed by hand, old scan, statement, a row with no text, an odd one, a transfer's other end
    db.old("source" to "MANUAL", "sender" to "Cash/manual", "bank" to "Cash", "amount_paise" to 1000L, "status" to "DONE", "category_id" to 1L, "occurred_at" to NOON - 99 * HOUR)
    db.exec("INSERT INTO imports(id,status,started_at) VALUES(7,'IMPORTED',1)")
    db.old("raw_text" to sbi("300.00", "FAKE RENT", "700000000003"), "amount_paise" to 30000L, "status" to "IMPORTED", "import_id" to 7L, "sms_key" to "k1", "occurred_at" to NOON - 900 * HOUR)
    db.exec("INSERT INTO scanned_sms(sms_key,import_id,kind,tx_id,created_at) VALUES('k1',7,'TX',5,1)")
    db.exec("INSERT INTO statement_imports(id,app,status,imported_at) VALUES(3,'PHONEPE','IMPORTED',1)")
    db.old("raw_text" to "Jan 01 Paid to Fake Books", "amount_paise" to 70000L, "source" to "STATEMENT", "sender" to "PhonePe", "status" to "IMPORTED",
      "stmt_import_id" to 3L, "txn_id" to "T77", "upi_ref" to "700000000004", "occurred_at" to NOON - 600 * HOUR)
    db.old("raw_text" to null, "sender" to null, "bank" to null, "amount_paise" to 1L, "occurred_at" to 5L)
    db.old("raw_text" to "\u0000 ₹ \n---\n[SMS] \n---\n🙂", "amount_paise" to 0L, "type" to "REFUND", "occurred_at" to 6L)
    db.old("type" to "CREDIT", "raw_text" to "x", "upi_ref" to r1, "occurred_at" to NOON + 1)
    db.exec("INSERT INTO unrecognized(raw_text,sender,source,received_at) VALUES('INR 5 something','VM-SBIUPI','SMS',?)", NOON)
    db.exec("INSERT INTO unrecognized(raw_text,sender,source,received_at,status,tx_id) VALUES('INR 6 something',NULL,'NOTIFICATION',?,'CONVERTED',2)", NOON)
    db.exec("INSERT INTO name_rules(name_key,kind,category_id,skip,updated_at) VALUES('fake tea','CATEGORY',1,0,1)")
  }

  @Test fun `nothing saved is lost or changed`() {
    val db = JdbcSqlDb.fresh(3)
    fill(db)
    val tx = db.query("SELECT * FROM transactions ORDER BY id")
    val rest = kept.associateWith { db.query("SELECT * FROM $it ORDER BY rowid") }
    Schema.migrate(db, 3, 4)
    val after = db.query("SELECT * FROM transactions ORDER BY id")
    assertEquals(tx, after.map { row -> row.filterKeys { it in tx[0].keys } })
    for (t in kept) assertEquals(t, rest[t], db.query("SELECT * FROM $t ORDER BY rowid"))
    assertEquals(0L, db.long("SELECT COUNT(*) FROM transactions t WHERE NOT EXISTS (SELECT 1 FROM evidence e WHERE e.tx_id=t.id)"))
    val w = World(db)
    // the payment saved twice is counted once and asked about; everything else counts as before
    assertEquals(listOf(2L to 3L), w.openPairs())
    assertEquals(4500L + 9900 + 1000 + 30000 + 70000 + 1, w.total())
    assertEquals(9900L, w.underReview())
  }

  @Test fun `version 1 upgrades all the way`() {
    val db = JdbcSqlDb.fresh(1)
    db.exec("INSERT INTO transactions(type,amount_paise,merchant,raw_text,source,sender,occurred_at,created_at,updated_at,upi_ref) VALUES('DEBIT',4500,'FAKE TEA',?,'SMS','VM-SBIUPI',?,?,?,?)", sbi("45.00", "FAKE TEA", r1), NOON, NOON, NOON, r1)
    db.exec("INSERT INTO unrecognized(raw_text,sender,source,received_at) VALUES('INR 5 something','VM-SBIUPI','SMS',7)")
    Schema.migrate(db, 1, 4)
    val w = World(db)
    assertEquals(4500L, w.total())
    assertEquals(Kind.REPEAT, w.sms(sbi("45.00", "FAKE TEA", r1), NOON).kind)
  }

  @Test fun `the same number saved twice is joined, unless he filled them in differently`() {
    val text = sbi("45.00", "FAKE TEA", r1)
    val w = upgrade { db ->
      db.old("raw_text" to text)
      db.old("raw_text" to "${paid("45", "Fake Tea")}. UPI Ref No $r1", "source" to "NOTIFICATION", "sender" to GPAY, "occurred_at" to NOON + HOUR, "status" to "DONE", "user_edited" to 1L, "category_id" to 1L)
    }
    assertEquals(1L, w.rows())
    val j = w.db.one("SELECT * FROM joins")!!
    assertEquals(2L, j.l("keep_id"))
    assertTrue(w.ledger.undoJoin(j.l("id")!!))
    assertEquals(2L, w.rows())

    val v = upgrade { db ->
      db.old("raw_text" to text, "status" to "DONE", "user_edited" to 1L, "category_id" to 2L, "note" to "mine")
      db.old("raw_text" to "${paid("45", "Fake Tea")}. UPI Ref No $r1", "source" to "NOTIFICATION", "sender" to GPAY, "occurred_at" to NOON + HOUR, "status" to "DONE", "user_edited" to 1L, "category_id" to 1L)
    }
    assertEquals(2L, v.rows())
    assertEquals(listOf(1L to 2L), v.openPairs())
    assertEquals(4500L, v.total())
  }

  @Test fun `d06 an old pair whose refs differ by a leading zero is joined, and can be undone`() {
    val w = upgrade { db ->
      db.old("raw_text" to sbi("45.00", "FAKE TEA", "051400000001"))
      db.old("raw_text" to "${paid("45", "Fake Tea")}. UPI Ref No 51400000001", "source" to "NOTIFICATION", "sender" to GPAY, "occurred_at" to NOON + 40 * HOUR)
      db.old("raw_text" to sbi("46.00", "FAKE TEA", "51400000001"), "amount_paise" to 4600L)
    }
    assertEquals(4500L + 4600, w.total())
    assertEquals(2L, w.rows())
    assertTrue(w.ledger.undoJoin(w.db.one("SELECT id FROM joins")!!.l("id")!!))
    assertEquals(3L, w.rows())
  }

  @Test fun `a second real payment with the same words is not swallowed after the update`() {
    val w = upgrade { it.old("raw_text" to paid("20", "Fake Tea"), "amount_paise" to 2000L, "source" to "NOTIFICATION", "sender" to GPAY) }
    // still in the shade when the new version starts reading it
    assertEquals(Kind.REPEAT, w.notif(paid("20", "Fake Tea"), NOON).kind)

    val v = upgrade { it.old("raw_text" to paid("20", "Fake Tea"), "amount_paise" to 2000L, "source" to "NOTIFICATION", "sender" to GPAY) }
    assertEquals(Kind.ASK, v.notif(paid("20", "Fake Tea"), NOON + 8 * HOUR).kind)
    assertEquals(2000L, v.underReview())

    val s = upgrade { it.old("raw_text" to "Rs.20.00 spent on your SBI Card at FAKE TEA", "amount_paise" to 2000L, "status" to "IMPORTED", "import_id" to 1L) }
    assertEquals(Kind.NEW, s.sms("Rs.20.00 spent on your SBI Card at FAKE TEA", NOON + 8 * HOUR).kind)
  }

  private fun scan(w: World, text: String, at: Long, sent: Long): Int {
    val h = HistoryStore(w.db)
    val id = h.startImport(1)
    h.processBatch(id, listOf(SmsMsg(1, "VM-SBIUPI", text, at, dateSent = sent)))
    h.finishScan(id)
    return h.commit(id, null).imported
  }

  @Test fun `an old payment whose time he changed is still recognised in a scan`() {
    val text = "Rs.20.00 spent on your SBI Card at FAKE TEA"
    val w = upgrade { it.old("raw_text" to text, "amount_paise" to 2000L, "user_edited" to 1L, "status" to "DONE", "occurred_at" to NOON - 30 * HOUR, "created_at" to NOON + 3 * SEC) }
    assertEquals(0, scan(w, text, NOON + 2 * SEC, NOON))
    assertEquals(2000L, w.total())
  }

  @Test fun `an SMS the old version joined into an app alert is recognised in a scan`() {
    val text = "Rs.20.00 spent on your SBI Card at FAKE TEA"
    val w = upgrade { it.old("raw_text" to "${paid("20", "Fake Tea")}\n---\n[SMS] $text", "amount_paise" to 2000L, "source" to "NOTIFICATION", "sender" to GPAY, "bank" to "GPay") }
    assertEquals(0, scan(w, text, NOON + 2 * SEC, NOON))
    assertTrue(w.openPairs().isEmpty())
    assertEquals(2000L, w.total())
  }

  private fun line(n: Int, paise: Long, utr: String?, txn: String?, raw: String, at: Long = NOON) =
    StatementRow(StatementApp.PHONEPE, n, TxType.DEBIT, paise, at, name = "Fake Books", utr = utr, txnId = txn, accountLast4 = null, raw = raw)

  @Test fun `importing an old statement again adds nothing and asks nothing`() {
    val w = upgrade { db ->
      db.exec("INSERT INTO statement_imports(id,app,status,imported_at) VALUES(3,'PHONEPE','IMPORTED',1)")
      // added by the import, with no number at all
      db.old("raw_text" to "line A", "amount_paise" to 70000L, "source" to "STATEMENT", "sender" to "PhonePe", "status" to "IMPORTED", "stmt_import_id" to 3L)
      // already there: the import filled in the numbers
      db.old("raw_text" to paid("99", "Fake Books"), "amount_paise" to 9900L, "source" to "NOTIFICATION", "sender" to PHONEPE, "upi_ref" to r2, "txn_id" to "T2", "occurred_at" to NOON + HOUR)
      db.exec("INSERT INTO statement_fills(import_id,tx_id,field,old_value,new_value) VALUES(3,2,'upi_ref',NULL,?)", r2)
      db.exec("INSERT INTO statement_fills(import_id,tx_id,field,old_value,new_value) VALUES(3,2,'txn_id',NULL,'T2')")
    }
    val store = StatementStore(w.db)
    val r = store.commit(StatementRead(StatementApp.PHONEPE, listOf(line(1, 70000, null, null, "line A"), line(2, 9900, r2, "T2", "line B", NOON + HOUR)), emptyList()), null)
    assertEquals(0, r.added)
    assertEquals(79900L, w.total())
    // undoing the old import still takes back what it added and filled in
    store.undo(r.importId)
    store.undo(3)
    assertEquals(9900L, w.total())
    assertEquals(null, w.tx(2).s("upi_ref"))
    assertEquals(null, w.tx(2).s("txn_id"))
  }

  @Test fun `undoing an old scan keeps the live alert that was joined to it`() {
    val w = upgrade { db ->
      db.exec("INSERT INTO imports(id,status,started_at) VALUES(7,'IMPORTED',1)")
      db.old("raw_text" to "${sbi("45.00", "FAKE TEA", r1)}\n---\n[NOTIFICATION] ${paid("45", "Fake Tea")}", "status" to "IMPORTED", "import_id" to 7L)
      // two SMS of one payment, as an old scan joined them
      db.old("raw_text" to "${sbi("60.00", "FAKE TEA", r2)}\n---\n${sbi("60.00", "FAKE TEA", r2)} .", "amount_paise" to 6000L, "status" to "IMPORTED", "import_id" to 7L)
    }
    val u = HistoryStore(w.db).undo(7)
    assertEquals(1, u.kept)
    assertEquals(1, u.removed)
    assertEquals(4500L, w.total())
  }

  /** Not a unit test: -Dperf=20000 prints how long a big database takes. */
  @Test fun `speed`() {
    val n = Integer.getInteger("perf", 0)
    if (n == 0) return
    val db = JdbcSqlDb.fresh(3)
    db.tx {
      for (i in 0 until n) {
        val tea = i % 3 == 0
        val paise = if (tea) 2000L else 100L * (1 + i % 700)
        val at = NOON - i * 2 * HOUR
        val sms = i % 2 == 0
        db.old("amount_paise" to paise, "occurred_at" to at, "status" to "IMPORTED", "bank" to if (sms) "SBI" else "GPay", "source" to if (sms) "SMS" else "NOTIFICATION",
          "sender" to if (sms) "VM-SBIUPI" else GPAY, "raw_text" to if (sms) sbi("${paise / 100}.00", "FAKE TEA", "8%011d".format(i)) else paid("${paise / 100}", "Fake Tea"))
      }
    }
    fun <T> timed(what: String, f: () -> T): T { val t = System.nanoTime(); return f().also { println("$what ${(System.nanoTime() - t) / 1_000_000} ms") } }
    timed("upgrade $n") { Schema.migrate(db, 3, 4) }
    val w = World(db)
    println("open ${w.openPairs().size} held ${w.count("SELECT COUNT(*) FROM transactions WHERE held=1")}")
    timed("recompute") { w.ledger.recompute() }
    timed("one alert") { w.sms(sbi("20.00", "FAKE TEA", "900000000001"), NOON + MIN) }
    val (a, b) = w.openPairs().last()
    timed("answer") { w.ledger.decidePair(a, b, true) }
    timed("undo") { w.ledger.undoJoin(w.db.long("SELECT MAX(id) FROM joins")!!) }
  }
}

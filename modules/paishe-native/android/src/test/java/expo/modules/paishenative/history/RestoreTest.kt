package expo.modules.paishenative.history

import expo.modules.paishenative.ledger.GPAY
import expo.modules.paishenative.ledger.HOUR
import expo.modules.paishenative.ledger.Kind
import expo.modules.paishenative.ledger.MIN
import expo.modules.paishenative.ledger.NOON
import expo.modules.paishenative.ledger.World
import expo.modules.paishenative.ledger.paid
import expo.modules.paishenative.ledger.sbi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Backup, then restore on this or another phone. The statements are what src/lib/backup.ts writes. */
class RestoreTest {
  private val r1 = "700000000001"
  private val r2 = "700000000002"

  private fun tables(db: SqlDb) = db.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite%' ORDER BY name").map { it.s("name")!! }

  /** What restoreStatements() in backup.ts makes of a backup of [db]. */
  private fun backup(db: SqlDb): List<Restore.Statement> {
    val out = mutableListOf<Restore.Statement>()
    val saved = tables(db).filter { it != "import_staging" && it != "seen_messages" }
    for (t in saved) out.add(Restore.Statement("DELETE FROM $t", emptyList()))
    for (t in saved) for (r in db.query(if (t == "scanned_sms") "SELECT rowid, * FROM $t" else "SELECT * FROM $t")) {
      val cols = r.keys.toList()
      out.add(Restore.Statement("INSERT INTO $t(${cols.joinToString(",")}) VALUES(${cols.joinToString(",") { "?" }})", cols.map { r[it] }))
    }
    return out
  }

  private fun restore(version: Int, statements: List<Restore.Statement>, to: SqlDb) {
    val scratch = JdbcSqlDb()
    Restore.build(scratch, version, statements)
    Restore.replaceAll(scratch, to, NOON)
  }

  private fun everything(db: SqlDb, leaveOut: Set<String> = emptySet()): List<String> = tables(db).filter { it != "seen_messages" && it != "import_staging" }
    .flatMap { t ->
      val hidden = db.query("PRAGMA table_info($t)").none { it.s("name") == "id" && it.s("type") == "INTEGER" }
      db.query(if (hidden && t == "scanned_sms") "SELECT rowid, * FROM $t" else "SELECT * FROM $t")
        .filter { it["key"] != "restored_at" }
        .map { r -> "$t " + (r - leaveOut).toSortedMap() }.sorted()
    }

  /** A phone with a join, an answered pair, an open question, a deleted payment, a flag, a split and a scan. */
  private fun phone(): World {
    val w = World()
    w.sms(sbi("45.00", "FAKE TEA", r1))
    val late = w.notif(paid("45", "Fake Tea"), NOON + 9 * MIN)
    w.answer(1, splits = listOf(expo.modules.paishenative.ledger.Split("Fake Friend", 2000)))
    w.ledger.decidePair(1, late.txId!!, same = true)
    w.sms(sbi("60.00", "FAKE SHOP", r2), NOON + HOUR)
    val other = w.notif(paid("60", "Someone Else"), NOON + HOUR + MIN)
    w.ledger.decidePair(other.candidates[0], other.txId!!, same = false)
    w.sms(sbi("70.00", "FAKE BOOKS", "700000000003"), NOON + 2 * HOUR)
    w.notif(paid("70", "Fake Books"), NOON + 2 * HOUR + MIN)
    val gone = w.sms(sbi("80.00", "FAKE GONE", "700000000004"), NOON + 30 * HOUR)
    w.ledger.answers.delete(gone.txId!!)
    w.ledger.flag(3, "CONFLICT", "x")
    // a hole in the hidden row numbers of scanned_sms, which join history points to
    for (i in 1..3) w.db.exec("INSERT INTO scanned_sms(sms_key,import_id,kind,tx_id,created_at) VALUES(?,1,'TX',?,1)", "k$i", if (i == 3) 3L else 1L)
    w.db.exec("DELETE FROM scanned_sms WHERE sms_key='k2'")
    return w
  }

  @Test fun `backup and restore keep everything exactly`() {
    val w = phone()
    val fresh = World()
    fresh.sms(sbi("999.00", "GETS REPLACED", "700000000099"))
    restore(4, backup(w.db), fresh.db)
    assertEquals(everything(w.db), everything(fresh.db))
    assertEquals(w.total(), fresh.total())
    assertEquals(w.underReview(), fresh.underReview())
    assertEquals(w.openPairs(), fresh.openPairs())
  }

  @Test fun `a join can still be undone after a restore`() {
    val w = phone()
    val sms = w.db.insert("INSERT INTO transactions(type,amount_paise,source,occurred_at,created_at,updated_at) VALUES('DEBIT',500,'SMS',1,1,1)")
    val app = w.db.insert("INSERT INTO transactions(type,amount_paise,source,occurred_at,created_at,updated_at) VALUES('DEBIT',500,'SMS',1,1,1)")
    w.db.exec("UPDATE scanned_sms SET tx_id=? WHERE sms_key='k3'", app)
    w.ledger.pair(sms, app)
    w.ledger.decidePair(sms, app, same = true)
    val b = backup(w.db)
    val join = w.db.long("SELECT MAX(id) FROM joins")!!
    w.ledger.undoJoin(join)
    val other = World()
    restore(4, b, other.db)
    assertTrue(other.ledger.undoJoin(join))
    assertEquals(app, other.db.long("SELECT tx_id FROM scanned_sms WHERE sms_key='k3'"))
    assertEquals(everything(w.db, setOf("undone_at")), everything(other.db, setOf("undone_at")))
  }

  @Test fun `the same alerts again after a restore bring back nothing`() {
    val w = phone()
    val other = World()
    restore(4, backup(w.db), other.db)
    val before = other.snapshot()
    other.sms(sbi("45.00", "FAKE TEA", r1))
    other.notif(paid("45", "Fake Tea"), NOON + 9 * MIN)
    other.sms(sbi("60.00", "FAKE SHOP", r2), NOON + HOUR)
    assertEquals(Kind.REPEAT, other.sms(sbi("80.00", "FAKE GONE", "700000000004"), NOON + 30 * HOUR).kind)
    assertEquals(before, other.snapshot())
    // and a late alert about the deleted one doesn't bring it back either
    other.notif("Paid ₹80 to Fake Gone. UPI Ref No 700000000004", NOON + 31 * HOUR)
    assertEquals(w.total(), other.total())
  }

  private fun oldPhone(version: Int): SqlDb {
    val db = JdbcSqlDb.fresh(version)
    val cols = "INSERT INTO transactions(type,amount_paise,merchant,upi_ref,raw_text,source,sender,occurred_at,created_at,updated_at,category_id,need_want,status) VALUES"
    db.exec("$cols('DEBIT',4500,'FAKE TEA',?,?,'SMS','VM-SBIUPI',?,?,?,1,'NEED','DONE')", r1, sbi("45.00", "FAKE TEA", r1), NOON, NOON, NOON)
    db.exec("$cols('DEBIT',4500,'Fake Tea',NULL,?,'NOTIFICATION',?,?,?,?,NULL,NULL,'PENDING')", paid("45", "Fake Tea"), GPAY, NOON + 9 * MIN, NOON + 9 * MIN, NOON + 9 * MIN)
    db.exec("$cols('DEBIT',9900,'FAKE SHOP',?,?,'SMS','VM-SBIUPI',?,?,?,1,'WANT','DONE')", r2, sbi("99.00", "FAKE SHOP", r2), NOON, NOON, NOON)
    db.exec("$cols('DEBIT',9900,NULL,?,?,'NOTIFICATION',?,?,?,?,NULL,NULL,'PENDING')", r2, "Paid ₹99. UPI Ref No $r2", GPAY, NOON + MIN, NOON + MIN, NOON + MIN)
    // from version 2 on the app saved these itself
    if (version >= 2) db.exec("UPDATE transactions SET bank=CASE source WHEN 'SMS' THEN 'SBI' ELSE 'GPay' END, name_key=lower(merchant)")
    db.exec("INSERT INTO unrecognized(raw_text,sender,source,received_at) VALUES('INR 5 something','VM-SBIUPI','SMS',7)")
    return db
  }

  @Test fun `a backup from an older version ends up exactly like updating the app would`() {
    for (version in 1..3) {
      val updated = oldPhone(version)
      val statements = backup(updated)
      Schema.migrate(updated, version, Schema.VERSION)
      val other = World()
      restore(version, statements, other.db)
      val clock = setOf("created_at", "decided_at")
      assertEquals("version $version", everything(updated, clock), everything(other.db, clock))
      assertEquals("version $version", "SBI", other.tx(1).s("bank"))
      assertEquals("version $version", "fake tea", other.tx(1).s("name_key"))
      assertEquals("version $version", 5L, other.count("SELECT COUNT(*) FROM evidence"))
      assertEquals("the same number: joined", 3L, other.tx(4).l("merged_into"))
      assertEquals("the late alert: asked", listOf(1L to 2L), other.openPairs())
      assertEquals(4500L + 9900L, other.total())
    }
  }

  @Test fun `a damaged backup changes nothing`() {
    val w = phone()
    val before = everything(w.db)
    val good = backup(w.db)
    val bad = listOf(
      good.map { if (it.sql.startsWith("INSERT INTO transactions")) it.copy(args = it.args.map { a -> if (a == "DEBIT") "NONSENSE" else a }) else it },
      good + Restore.Statement("INSERT INTO no_such_table(x) VALUES(1)", emptyList()),
      good.filter { !it.sql.startsWith("INSERT INTO categories") },
    )
    for ((i, b) in bad.withIndex()) {
      var failed = false
      try { restore(4, b, w.db) } catch (_: Exception) { failed = true }
      assertTrue("case $i", failed)
      assertEquals("case $i", before, everything(w.db))
    }
    var refused = false
    try { restore(5, good, w.db) } catch (_: IllegalArgumentException) { refused = true }
    assertTrue(refused)
  }

  @Test fun `a source with a table missing or nothing in it never replaces saved data`() {
    val w = phone()
    val before = everything(w.db)
    val noAlerts = JdbcSqlDb.fresh().also { it.exec("DROP TABLE evidence") }
    val empty = JdbcSqlDb.fresh().also { it.exec("DELETE FROM categories") }
    for ((i, from) in listOf(noAlerts, empty, JdbcSqlDb()).withIndex()) {
      var failed = false
      try { Restore.replaceAll(from, w.db, NOON) } catch (_: IllegalStateException) { failed = true }
      assertTrue("case $i", failed)
      assertEquals("case $i", before, everything(w.db))
    }
  }

  @Test fun `numbers of payments that are gone are not used again`() {
    val w = phone()
    val b = backup(w.db)
    val later = w.sms(sbi("500.00", "FAKE BOOK SHOP", "700000000050"), NOON + 40 * HOUR).txId!!
    restore(4, b, w.db)
    val next = w.sms(sbi("99.00", "FAKE MEDICAL", "700000000051"), NOON + 41 * HOUR).txId!!
    assertNotEquals(later, next)
    assertTrue(next > later)
  }

  @Test fun `a restore never switches the lock off, and ends an unfinished scan`() {
    val w = phone()
    w.db.exec("INSERT INTO imports(status,started_at) VALUES('READY',1)")
    val b = backup(w.db)
    w.db.exec("UPDATE settings SET value='1' WHERE key='lock_enabled'")
    restore(4, b, w.db)
    assertEquals("1", w.db.one("SELECT value FROM settings WHERE key='lock_enabled'")!!.s("value"))
    assertEquals(NOON.toString(), w.db.one("SELECT value FROM settings WHERE key='restored_at'")!!.s("value"))
    assertEquals(null, HistoryStore(w.db).activeImport())
    val off = World()
    restore(4, b, off.db)
    assertEquals("0", off.db.one("SELECT value FROM settings WHERE key='lock_enabled'")!!.s("value"))
  }

  @Test fun `the safety copy is complete`() {
    val w = phone()
    val copy = JdbcSqlDb.fresh()
    Restore.copyAll(w.db, copy)
    assertEquals(everything(w.db), everything(copy))
    assertFalse(everything(copy).isEmpty())
  }
}

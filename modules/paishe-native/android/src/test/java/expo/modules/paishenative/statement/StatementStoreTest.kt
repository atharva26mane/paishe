package expo.modules.paishenative.statement

import expo.modules.paishenative.history.HistoryStore
import expo.modules.paishenative.history.JdbcSqlDb
import expo.modules.paishenative.history.l
import expo.modules.paishenative.history.long
import expo.modules.paishenative.history.one
import expo.modules.paishenative.history.s
import expo.modules.paishenative.logic.TxType
import expo.modules.paishenative.statement.logic.RowStatus
import expo.modules.paishenative.statement.logic.StatementApp
import expo.modules.paishenative.statement.logic.StatementRead
import expo.modules.paishenative.statement.logic.StatementRow
import expo.modules.paishenative.statement.logic.StatementStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Statement import against the real schema (sqlite-jdbc). All data is made up. */
class StatementStoreTest {
  private var now = 1_800_000_000_000L
  private val db = JdbcSqlDb.fresh()
  private val store = StatementStore(db, java.time.ZoneId.of("Asia/Kolkata")) { now++ }
  private val t0 = 1_766_000_000_000L
  private val min = 60_000L

  private fun count(sql: String, vararg a: Any?) = db.long(sql, *a) ?: 0

  private fun row(
    line: Int, paise: Long, utr: String?, name: String = "Fake Tea Stall", type: TxType = TxType.DEBIT,
    time: Long = t0 + line * 60 * min, txn: String? = "T$line", acct: String? = "4444", status: RowStatus = RowStatus.SUCCESS,
    app: StatementApp = StatementApp.PHONEPE, bankName: String? = null,
  ) = StatementRow(app, line, type, paise, time, name = name, utr = utr, txnId = txn, accountLast4 = acct, status = status,
    raw = "line $line", bankName = bankName)

  private fun read(vararg rows: StatementRow) = StatementRead(StatementApp.PHONEPE, rows.toList(), emptyList())

  private fun smsTx(paise: Long, time: Long, ref: String?, merchant: String?, edited: Int = 0, bank: String = "SBI", acct: String = "4444"): Long =
    db.insert(
      "INSERT INTO transactions(type,amount_paise,merchant,account_last4,upi_ref,raw_text,source,sender,occurred_at,created_at,updated_at,status,user_edited,bank) " +
        "VALUES('DEBIT',?,?,?,?,'fake sms','SMS','VM-SBIUPI',?,?,?,'DONE',?,?)",
      paise, merchant, acct, ref, time, time, time, edited, bank,
    )

  @Test fun importSavesImportedPaymentsWithCleanNames() {
    val r = store.commit(read(row(1, 4500, "500000000001", name = "Fake Tea Stall  ☕"), row(2, 125050, "500000000002", name = "Fake Friend", type = TxType.CREDIT)), emptySet(), null)
    assertEquals(2, r.added)
    val tx = db.one("SELECT * FROM transactions WHERE upi_ref='500000000001'")!!
    assertEquals("IMPORTED", tx.s("status"))
    assertEquals(1L, tx.l("reminded"))
    assertEquals("STATEMENT", tx.s("source"))
    assertEquals("PhonePe", tx.s("sender"))
    assertEquals("Fake Tea Stall", tx.s("merchant"))
    assertEquals("Fake Tea Stall  ☕", tx.s("merchant_raw"))
    assertEquals("fake tea stall", tx.s("name_key"))
    assertEquals("T1", tx.s("txn_id"))
    assertEquals(0L, count("SELECT COUNT(*) FROM transactions WHERE status='PENDING'"))
  }

  @Test fun importingTheSameFileTwiceAddsNothing() {
    val f = read(*(1..300).map { row(it, 1000L + it, "5000000%05d".format(it)) }.toTypedArray())
    assertEquals(300, store.commit(f, emptySet(), null).added)
    val again = store.commit(f, emptySet(), null)
    assertEquals(0, again.added)
    assertEquals(300, again.already)
    assertEquals(0, again.filled)
    assertEquals(300L, count("SELECT COUNT(*) FROM transactions"))
  }

  @Test fun existingPaymentGetsOnlyMissingDetailsAndUndoPutsThemBack() {
    val id = smsTx(4500, t0 + 60 * min + 30_000, "500000000001", "teastall@ybl", acct = "")
    db.exec("UPDATE transactions SET account_last4=NULL WHERE id=?", id)
    val r = store.commit(read(row(1, 4500, "500000000001")), emptySet(), null)
    assertEquals(0, r.added)
    assertEquals(1, r.filled)
    val tx = db.one("SELECT * FROM transactions WHERE id=?", id)!!
    assertEquals("Fake Tea Stall", tx.s("merchant"))
    assertEquals("fake tea stall", tx.s("name_key"))
    assertEquals("4444", tx.s("account_last4"))
    assertEquals("T1", tx.s("txn_id"))
    assertEquals(4500L, tx.l("amount_paise"))
    assertEquals("DONE", tx.s("status"))
    store.undo(r.importId)
    val back = db.one("SELECT * FROM transactions WHERE id=?", id)!!
    assertEquals("teastall@ybl", back.s("merchant"))
    assertNull(back.s("account_last4"))
    assertNull(back.s("txn_id"))
  }

  @Test fun handEditedNameIsNeverReplaced() {
    val id = smsTx(4500, t0 + 60 * min, "500000000001", "chai", edited = 1)
    store.commit(read(row(1, 4500, "500000000001")), emptySet(), null)
    assertEquals("chai", db.one("SELECT merchant FROM transactions WHERE id=?", id)!!.s("merchant"))
  }

  @Test fun possibleDuplicateIsAddedOnlyWhenChosen() {
    smsTx(4500, t0 + 60 * min + 60_000, null, "Tea")
    smsTx(9900, t0 + 120 * min + 60_000, null, "Shop")
    val f = read(row(1, 4500, "500000000001"), row(2, 9900, "500000000002"))
    val r = store.commit(f, setOf(2), null)
    assertEquals(1, r.added)
    assertEquals(1, r.possibleAdded)
    assertEquals(1L, count("SELECT COUNT(*) FROM transactions WHERE amount_paise=4500"))
    assertEquals(2L, count("SELECT COUNT(*) FROM transactions WHERE amount_paise=9900"))
    assertEquals(1L, count("SELECT possible_skipped FROM statement_imports WHERE id=?", r.importId))
  }

  @Test fun failedPaymentsAreLeftOut() {
    val r = store.commit(read(row(1, 4500, "500000000001", status = RowStatus.FAILED), row(2, 100, "500000000002")), emptySet(), null)
    assertEquals(1, r.added)
    assertEquals(0L, count("SELECT COUNT(*) FROM transactions WHERE amount_paise=4500"))
    assertEquals(1L, count("SELECT failed_count FROM statement_imports"))
  }

  @Test fun undoRemovesImportedButKeepsHandEdits() {
    val r = store.commit(read(row(1, 4500, "500000000001"), row(2, 100, "500000000002")), emptySet(), null)
    db.exec("UPDATE transactions SET user_edited=1, need_want='NEED' WHERE upi_ref='500000000002'")
    val u = store.undo(r.importId)
    assertEquals(1, u.removed)
    assertEquals(1, u.kept)
    assertEquals(1L, count("SELECT COUNT(*) FROM transactions"))
    assertEquals("UNDONE", db.one("SELECT status FROM statement_imports WHERE id=?", r.importId)!!.s("status"))
    // after undo the same file imports again (only the one he kept is already there)
    assertEquals(1, store.commit(read(row(1, 4500, "500000000001"), row(2, 100, "500000000002")), emptySet(), null).added)
  }

  @Test fun categoryRuleForANameFillsImports() {
    val food = db.one("SELECT id FROM categories WHERE kind='CATEGORY' AND name='Food'")!!.l("id")!!
    HistoryStore(db).applyNameRule("fake tea stall", "CATEGORY", food, false)
    store.commit(read(row(1, 4500, "500000000001")), emptySet(), null)
    val tx = db.one("SELECT category_id, category_by FROM transactions")!!
    assertEquals(food, tx.l("category_id"))
    assertEquals("RULE", tx.s("category_by"))
  }

  @Test fun ownNameIsASelfTransfer() {
    db.exec("UPDATE settings SET value=? WHERE key='own_names'", "[\"Fake Me\"]")
    store.commit(read(row(1, 500000, "500000000001", name = "FAKE ME")), emptySet(), null)
    val tx = db.one("SELECT t.suggested_role, c.role FROM transactions t LEFT JOIN categories c ON c.id=t.category_id")!!
    assertEquals("SELF_TRANSFER", tx.s("suggested_role"))
    assertEquals("SELF_TRANSFER", tx.s("role"))
  }

  @Test fun banks() {
    smsTx(1, t0 - 400 * 24 * 60 * min, "1", "x", bank = "ICICI", acct = "1234")
    assertEquals("ICICI", store.bankFor(row(1, 1, null, acct = "1234")))
    assertEquals("ICICI", store.bankFor(row(1, 1, null, acct = "34")))
    assertEquals("PhonePe", store.bankFor(row(1, 1, null, acct = "9999")))
    assertEquals("SBI", store.bankFor(row(1, 1, null, app = StatementApp.GPAY, bankName = "State Bank of India")))
  }
}

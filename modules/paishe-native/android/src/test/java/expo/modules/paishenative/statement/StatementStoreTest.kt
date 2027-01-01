package expo.modules.paishenative.statement

import expo.modules.paishenative.history.HistoryStore
import expo.modules.paishenative.history.JdbcSqlDb
import expo.modules.paishenative.history.l
import expo.modules.paishenative.history.long
import expo.modules.paishenative.history.one
import expo.modules.paishenative.history.s
import expo.modules.paishenative.ledger.Alert
import expo.modules.paishenative.ledger.Ledger
import expo.modules.paishenative.logic.ParsedTx
import expo.modules.paishenative.logic.Sources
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

  /** A payment the live SMS receiver saved, with the details a test needs. */
  private fun smsTx(paise: Long, time: Long, ref: String?, merchant: String?, edited: Int = 0, bank: String = "SBI", acct: String = "4444"): Long {
    val text = "fake sms ${++smsSeen}"
    val sender = "VM-${bank}UPI"
    val out = Ledger(db, java.time.ZoneId.of("Asia/Kolkata")) { now++ }.ingest(
      Alert(Sources.SMS, sender, text, receivedAt = time, sentAt = time, parsed = ParsedTx(TxType.DEBIT, paise, merchant, acct.ifEmpty { null }, ref, null, text, Sources.SMS, sender, time)),
    )
    db.exec("UPDATE transactions SET status='DONE', user_edited=? WHERE id=?", edited, out.txId)
    return out.txId!!
  }
  private var smsSeen = 0

  @Test fun importSavesImportedPaymentsWithCleanNames() {
    val r = store.commit(read(row(1, 4500, "500000000001", name = "Fake Tea Stall  ☕"), row(2, 125050, "500000000002", name = "Fake Friend", type = TxType.CREDIT)), null)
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
    assertEquals(300, store.commit(f, null).added)
    val again = store.commit(f, null)
    assertEquals(0, again.added)
    assertEquals(300, again.already)
    assertEquals(0, again.filled)
    assertEquals(300L, count("SELECT COUNT(*) FROM transactions"))
  }

  @Test fun existingPaymentGetsOnlyMissingDetailsAndUndoPutsThemBack() {
    val id = smsTx(4500, t0 + 60 * min + 30_000, "500000000001", "teastall@ybl", acct = "")
    val r = store.commit(read(row(1, 4500, "500000000001")), null)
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
    store.commit(read(row(1, 4500, "500000000001")), null)
    assertEquals("chai", db.one("SELECT merchant FROM transactions WHERE id=?", id)!!.s("merchant"))
  }

  @Test fun possibleDuplicateIsHeldForReviewAndCountedOnce() {
    smsTx(4500, t0 + 60 * min + 60_000, null, "Tea")
    val f = read(row(1, 4500, "500000000001"), row(2, 9900, "500000000002"))
    val (_, summary) = store.preview(f, 2)
    assertEquals(1, summary.possibleDuplicates)
    assertEquals(9900L, summary.spentPaise)
    assertEquals(1L, count("SELECT COUNT(*) FROM transactions"))
    val r = store.commit(f, null)
    assertEquals(2, r.added)
    assertEquals(1, r.toReview)
    assertEquals(1L, count("SELECT COUNT(*) FROM payments WHERE amount_paise=4500 AND held=0"))
    assertEquals(1L, count("SELECT COUNT(*) FROM pairs WHERE status='OPEN'"))
  }

  @Test fun failedPaymentsAreLeftOut() {
    val r = store.commit(read(row(1, 4500, "500000000001", status = RowStatus.FAILED), row(2, 100, "500000000002")), null)
    assertEquals(1, r.added)
    assertEquals(0L, count("SELECT COUNT(*) FROM transactions WHERE amount_paise=4500"))
    assertEquals(1L, count("SELECT failed_count FROM statement_imports"))
  }

  @Test fun undoRemovesImportedButKeepsHandEdits() {
    val r = store.commit(read(row(1, 4500, "500000000001"), row(2, 100, "500000000002")), null)
    db.exec("UPDATE transactions SET user_edited=1, need_want='NEED' WHERE upi_ref='500000000002'")
    val u = store.undo(r.importId)
    assertEquals(1, u.removed)
    assertEquals(1, u.kept)
    assertEquals(1L, count("SELECT COUNT(*) FROM transactions"))
    assertEquals("UNDONE", db.one("SELECT status FROM statement_imports WHERE id=?", r.importId)!!.s("status"))
    // after undo the same file imports again (only the one he kept is already there)
    assertEquals(1, store.commit(read(row(1, 4500, "500000000001"), row(2, 100, "500000000002")), null).added)
  }

  private fun paise() = count("SELECT COALESCE(SUM(amount_paise),0) FROM payments WHERE held=0")

  @Test fun aStatementRefWithoutItsZeroIsTheSamePayment() {
    smsTx(4500, t0 + 60 * min, "051400000001", "Tea")
    val r = store.commit(read(row(1, 4500, "51400000001"), row(2, 300, "051400000002"), row(3, 300, "51400000002")), null)
    assertEquals(listOf(1, 1), listOf(r.added, r.already))
    assertEquals(4800L, paise())
  }

  @Test fun categoryRuleForANameFillsImports() {
    val food = db.one("SELECT id FROM categories WHERE kind='CATEGORY' AND name='Food'")!!.l("id")!!
    HistoryStore(db).applyNameRule("fake tea stall", "CATEGORY", food, false)
    store.commit(read(row(1, 4500, "500000000001")), null)
    val tx = db.one("SELECT category_id, category_by FROM transactions")!!
    assertEquals(food, tx.l("category_id"))
    assertEquals("RULE", tx.s("category_by"))
  }

  @Test fun ownNameIsASelfTransfer() {
    db.exec("UPDATE settings SET value=? WHERE key='own_names'", "[\"Fake Me\"]")
    store.commit(read(row(1, 500000, "500000000001", name = "FAKE ME")), null)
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

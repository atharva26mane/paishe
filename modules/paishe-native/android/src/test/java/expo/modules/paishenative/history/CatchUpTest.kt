package expo.modules.paishenative.history

import expo.modules.paishenative.history.HistoryStore.CatchUp
import expo.modules.paishenative.ledger.Alert
import expo.modules.paishenative.ledger.Ledger
import expo.modules.paishenative.logic.Sources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The check after an app update: SMS from a time on, through the normal scan + import.
 * Made-up inbox only ([FakeInbox]).
 */
class CatchUpTest {
  private var now = 1_800_000_000_000L
  private val db = JdbcSqlDb.fresh()
  private val store = HistoryStore(db) { now++ }
  private val inbox = FakeInbox.build(600)
  private val since = inbox.msgs[500].date

  private fun count(sql: String, vararg args: Any?): Long = db.long(sql, *args) ?: 0

  @Test
  fun `reads only the SMS from that time on and saves them as one import`() {
    val r = store.catchUp(since, inbox)
    assertEquals(CatchUp.DONE, r.status)
    assertEquals(inbox.msgs.count { it.date >= since }.toLong(), r.checked)
    assertTrue(r.added > 0)
    assertEquals(0L, count("SELECT COUNT(*) FROM transactions WHERE occurred_at < ?", since))
    assertEquals(r.added.toLong(), count("SELECT COUNT(*) FROM transactions WHERE import_id IS NOT NULL"))
    assertEquals(0L, count("SELECT COUNT(*) FROM transactions WHERE status='PENDING'"))
    assertEquals(1L, count("SELECT COUNT(*) FROM imports WHERE status='IMPORTED'"))
    assertEquals(0L, count("SELECT COUNT(*) FROM imports WHERE status IN ('SCANNING','READY')"))
    assertEquals(0L, count("SELECT COUNT(*) FROM import_staging"))
  }

  @Test
  fun `an SMS the live receiver saved before the update is not added again`() {
    val m = inbox.msgs.drop(500).first { it.body.contains("Refno") && it.body.contains("debited") }
    Ledger(db) { now++ }.ingest(Alert(Sources.SMS, m.address, m.body, receivedAt = m.date, sentAt = m.date))
    assertEquals(1L, count("SELECT COUNT(*) FROM transactions WHERE raw_text=?", m.body))
    val r = store.catchUp(since - 30 * 60_000L, inbox)
    assertEquals(CatchUp.DONE, r.status)
    assertEquals(1L, count("SELECT COUNT(*) FROM transactions WHERE raw_text=?", m.body))
    assertEquals("PENDING", db.one("SELECT status FROM transactions WHERE raw_text=?", m.body)!!.s("status"))
    assertTrue(r.already >= 1)
  }

  @Test
  fun `running it again adds nothing and lists no empty import`() {
    val first = store.catchUp(since, inbox)
    val payments = count("SELECT COUNT(*) FROM transactions")
    val r = store.catchUp(since, inbox)
    assertEquals(CatchUp.DONE, r.status)
    assertEquals(0, r.added)
    assertEquals(0, r.unclear)
    assertEquals(payments, count("SELECT COUNT(*) FROM transactions"))
    assertEquals(1L, count("SELECT COUNT(*) FROM imports WHERE status='IMPORTED'"))
    assertEquals(first.added.toLong(), db.long("SELECT new_count FROM imports WHERE status='IMPORTED'"))
  }

  @Test
  fun `a full scan afterwards does not add them twice`() {
    store.catchUp(since, inbox)
    val id = store.startImport(inbox.count())
    assertTrue(HistoryScanner(store, inbox, 300).run(id))
    store.commit(id, null)
    assertEquals(
      0L,
      count("SELECT COUNT(*) FROM (SELECT raw_text FROM transactions WHERE raw_text LIKE '%Refno%' AND merged_into IS NULL GROUP BY raw_text HAVING COUNT(*) > 1)"),
    )
  }

  @Test
  fun `an open scan is left alone`() {
    val open = store.startImport(inbox.count())
    val r = store.catchUp(since, inbox)
    assertEquals(CatchUp.SCAN_OPEN, r.status)
    assertEquals("SCANNING", store.getImport(open)!!.status)
    assertEquals(1L, count("SELECT COUNT(*) FROM imports"))
    assertEquals(0L, count("SELECT COUNT(*) FROM transactions"))
  }

  @Test
  fun `cancelled in Scan old messages meanwhile - stops, saves nothing`() {
    val cancelling = object : SmsSource {
      override fun count() = inbox.count()
      override fun after(date: Long, id: Long, limit: Int): List<SmsMsg> {
        store.activeImport()?.let { store.cancel(it.id) }
        return inbox.after(date, id, limit)
      }
    }
    val r = store.catchUp(since, cancelling)
    assertEquals(CatchUp.STOPPED, r.status)
    assertEquals(0L, count("SELECT COUNT(*) FROM transactions"))
    assertEquals(0L, count("SELECT COUNT(*) FROM imports WHERE status IN ('SCANNING','READY')"))
  }

  @Test
  fun `a failure leaves no open scan behind`() {
    val broken = object : SmsSource {
      override fun count() = 0L
      override fun after(date: Long, id: Long, limit: Int): List<SmsMsg> = throw IllegalStateException("inbox gone")
    }
    try {
      store.catchUp(since, broken)
      throw AssertionError("should fail")
    } catch (_: IllegalStateException) {
    }
    assertEquals(0L, count("SELECT COUNT(*) FROM imports WHERE status IN ('SCANNING','READY')"))
    // his next scan starts fresh, from the inbox's start
    val id = store.startImport(inbox.count())
    assertEquals(-1L, store.getImport(id)!!.cursorDate)
  }
}

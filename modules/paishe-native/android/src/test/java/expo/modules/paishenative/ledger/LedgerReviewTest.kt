package expo.modules.paishenative.ledger

import expo.modules.paishenative.history.HistoryStore
import expo.modules.paishenative.history.SmsMsg
import expo.modules.paishenative.history.l
import expo.modules.paishenative.history.long
import expo.modules.paishenative.history.one
import expo.modules.paishenative.history.s
import expo.modules.paishenative.logic.ParsedTx
import expo.modules.paishenative.logic.Sources
import expo.modules.paishenative.logic.TxType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sequences found while trying to break the matching. All data invented. */
class LedgerReviewTest {
  private val r1 = "700000000001"
  private val r2 = "700000000002"

  /** An alert of any source with exactly the details a case needs. */
  private fun World.alert(
    from: String, at: Long, ref: String? = null, acct: String? = null, appId: String? = null, paise: Long = 50000,
    type: TxType = TxType.DEBIT, text: String = "$from $at $ref $acct $appId", key: String = "$from|$at", unknown: Boolean = false,
    name: String? = "Fake Shop",
  ): Outcome {
    val sms = from.startsWith("VM-")
    val source = if (sms) Sources.SMS else Sources.NOTIFICATION
    return ledger.ingest(
      Alert(
        source, from, text, receivedAt = at, sentAt = at, postKey = if (sms) null else key,
        parsed = ParsedTx(type, paise, name, acct, ref, null, text, source, from, at, appTxnId = appId, unknownSender = unknown),
      ),
    )
  }

  private fun World.same(a: Outcome, b: Outcome, keep: Outcome? = null) =
    ledger.decidePair(ledger.current(a.txId!!), ledger.current(b.txId!!), true, keep?.txId)

  // ------------------------------------------------------------ refs

  @Test fun `P2 an app alert that says credited to their account adds no income`() {
    val w = World()
    w.sms(sbi("45.00", "FAKE TEA", r1))
    assertEquals(Kind.ASK, w.notif("₹45 sent to Fake Tea. Credited to their bank account XX2222", NOON + SEC).kind)
    assertEquals(listOf(4500L, 0L), listOf(w.total(), w.total("CREDIT")))
  }

  @Test fun `d06 a ref with its leading zeros dropped is the same ref`() {
    for ((a, b) in listOf("051400000001" to "51400000001", "51400000001" to "051400000001", "0051400000001" to "0000051400000001")) {
      val w = World()
      w.sms(sbi("45.00", "FAKE TEA", a))
      val o = w.notif("Paid ₹45 to Fake Tea. UPI Ref No $b", NOON + 10 * MIN)
      assertEquals("$a $b", Kind.JOINED, o.kind)
      assertEquals(listOf(1L, 4500L), listOf(w.rows(), w.total()))
      // he still sees each ref as it was written
      assertEquals(listOf(a, b), w.db.query("SELECT upi_ref FROM evidence ORDER BY id").map { it.s("upi_ref") })
    }
  }

  @Test fun `d06 the same ref still needs the same amount, type and account`() {
    val w = World()
    w.alert("VM-SBIUPI", NOON, ref = "051400000001", acct = "1111")
    w.alert(GPAY, NOON + MIN, ref = "51400000001", paise = 50100)
    w.alert(PHONEPE, NOON + 2 * MIN, ref = "51400000001", type = TxType.CREDIT)
    w.alert(BANKAPP, NOON + 3 * MIN, ref = "51400000001", acct = "2222")
    assertEquals(4L, w.rows())
    assertEquals(0L, w.count("SELECT COUNT(*) FROM joins"))
    // zeros anywhere else, and refs with letters, are different refs
    val v = World()
    for ((i, r) in listOf("510400000001", "51400000001", "514000000010", "FAKEH00355123456", "FAKEH0355123456").withIndex())
      v.alert(listOf(GPAY, PHONEPE, BANKAPP, GMAIL, "VM-SBIUPI")[i], NOON + i * MIN, ref = r)
    assertEquals(5L, v.rows())
    assertEquals(0, v.openPairs().size)
    assertEquals(250000L, v.total())
  }

  @Test fun `d06 a late ref without its zero settles an open question`() {
    val w = World()
    val a = w.alert("VM-SBIUPI", NOON, ref = "051400000001")
    val b = w.alert(GPAY, NOON + MIN)
    assertEquals(Kind.ASK, b.kind)
    // the app alert is updated and now shows the number, without its zero
    w.alert(GPAY, NOON + MIN, ref = "51400000001", text = "updated")
    assertEquals(listOf(1L, 50000L), listOf(w.rows(), w.total()))
    assertEquals(0, w.openPairs().size)
    assertEquals(w.ledger.current(a.txId!!), w.ledger.current(b.txId!!))
  }

  @Test fun `d06 undoing a join takes along a later alert whose ref lost its zero`() {
    val w = World()
    val a = w.alert("VM-SBIUPI", NOON)
    val b = w.alert(GPAY, NOON + MIN, ref = "051400000001")
    val j = (w.same(a, b, a) as Decided.Joined).joinId
    val late = w.alert(PHONEPE, NOON + 2 * MIN, ref = "51400000001")
    assertEquals(Kind.JOINED, late.kind)
    assertTrue(w.ledger.undoJoin(j))
    assertEquals(b.txId, w.db.long("SELECT tx_id FROM evidence WHERE id=?", late.evidenceId))
  }

  @Test fun `d06 a payment and its reversal match without the zero too`() {
    val w = World()
    w.alert("VM-SBIUPI", NOON, ref = "051400000001")
    w.alert("VM-SBIUPI", NOON + HOUR, ref = "51400000001", type = TxType.REFUND)
    w.alert("VM-SBIUPI", NOON + 2 * HOUR, ref = "51400000002", type = TxType.REFUND)
    assertEquals(listOf(0L, 50000L), listOf(w.total(), w.total("REFUND")))
  }

  @Test fun `M18 later messages of a format he taught keep their ref`() {
    fun text(amount: String, ref: String) = "XYZ Wallet XX88: INR $amount at FAKE CAFE UPI Ref $ref"
    val w = World()
    assertEquals(Kind.UNRECOGNIZED, w.sms(text("45.00", r1), from = "VM-XYZBNK").kind)
    val key = w.db.one("SELECT format_key FROM unrecognized")!!.s("format_key")!!
    assertEquals(1, HistoryStore(w.db).fixFormat(key, "TX", TxType.DEBIT, 1))
    // a day later, so nothing but the ref can tie the two together
    val sms = w.sms(text("99.00", r2), NOON + 30 * HOUR, from = "VM-XYZBNK")
    assertEquals(Kind.NEW, sms.kind)
    assertEquals(r2, w.tx(sms.txId!!).s("upi_ref"))
    assertEquals(Kind.JOINED, w.notif("Paid ₹99 to Fake Cafe. UPI Ref No $r2", NOON + 30 * HOUR + MIN).kind)
    assertEquals(4500L + 9900, w.total())
    // and through a scan of old messages
    val store = HistoryStore(w.db)
    val id = store.startImport(1)
    store.processBatch(id, listOf(SmsMsg(1, "VM-XYZBNK", text("12.00", "700000000003"), NOON - 90 * HOUR)))
    assertEquals("700000000003", w.db.one("SELECT upi_ref FROM import_staging")!!.s("upi_ref"))
  }

  @Test fun `M18 a ref that is not certain is left out`() {
    val store = HistoryStore(World().db)
    fun ref(t: String) = store.txFromFormat(t, "VM-XYZBNK", Sources.SMS, NOON, HistoryStore.FormatRule("TX", TxType.DEBIT, 0))!!.upiRef
    assertEquals(null, ref("INR 45.00 at FAKE CAFE"))
    assertEquals(null, ref("INR 45.00 at FAKE CAFE call 9000000000"))
    assertEquals(null, ref("INR 45.00 to 9000000000@fakebank"))
    assertEquals(null, ref("INR 45.00 at FAKE CAFE order ref 700000000001"))
    assertEquals("two different refs: which one is this payment's?", null, ref("INR 45.00 at FAKE CAFE Ref $r1 UPI Ref $r2"))
    assertEquals(r1, ref("INR 45.00 at FAKE CAFE Ref $r1. UPI Ref No $r1"))
  }

  // ------------------------------------------------------------ what is counted

  @Test fun `payments from two accounts and one app alert are two payments`() {
    val w = World()
    w.alert("VM-SBIUPI", NOON, r1, "1111")
    w.alert("VM-ICICIB", NOON + HOUR, r2, "2222")
    w.alert(GPAY, NOON + 2 * HOUR)
    assertEquals(100000L, w.total())
    assertEquals(50000L, w.underReview())
  }

  @Test fun `alerts more than a day apart are two payments even with one in between`() {
    val w = World()
    w.alert(GPAY, NOON)
    w.alert(PHONEPE, NOON + 20 * HOUR)
    w.alert("VM-SBIUPI", NOON + 40 * HOUR, r1)
    assertEquals(100000L, w.total())
  }

  @Test fun `after he says Different a third alert does not hide one of them`() {
    val w = World()
    val a = w.alert("VM-SBIUPI", NOON, r1)
    val b = w.alert(GPAY, NOON + MIN)
    w.ledger.decidePair(a.txId!!, b.txId!!, false)
    assertEquals(100000L, w.total())
    w.alert(BANKAPP, NOON + 2 * MIN)
    assertEquals(100000L, w.total())
  }

  @Test fun `a known app's alert counts even if an unknown sender reported the money first`() {
    val w = World()
    w.alert("VM-FAKEXX", NOON, type = TxType.CREDIT, unknown = true)
    assertEquals(0L, w.total("CREDIT"))
    val n = w.alert(GPAY, NOON + MIN, type = TxType.CREDIT)
    assertEquals(50000L, w.total("CREDIT"))
    val (a, b) = w.openPairs().single()
    w.ledger.decidePair(a, b, true)
    assertEquals(50000L, w.total("CREDIT"))
    assertEquals(0L, w.tx(w.ledger.current(n.txId!!)).l("held"))
  }

  @Test fun `one deleted payment uses up one of two late alerts`() {
    val w = World()
    val gone = w.alert("VM-SBIUPI", NOON, r1)
    w.ledger.answers.delete(gone.txId!!)
    w.alert(GPAY, NOON + MIN)
    assertEquals(0L, w.total())
    w.alert(GPAY, NOON + 2 * MIN)
    assertEquals(50000L, w.total())
  }

  @Test fun `a reversed payment and its app alert add nothing`() {
    val w = World()
    w.alert(GPAY, NOON)
    w.alert("VM-SBIUPI", NOON + MIN, r1)
    w.alert("VM-SBIUPI", NOON + HOUR, r1, type = TxType.REFUND)
    assertEquals(0L, w.total("DEBIT"))
    assertEquals(0L, w.total("REFUND"))
  }

  // ------------------------------------------------------------ joins

  @Test fun `joining the ends of a chain moves the open question`() {
    val w = World()
    val a = w.alert(GPAY, NOON)
    val b = w.alert("VM-SBIUPI", NOON + 30 * HOUR, r1)
    val c = w.alert(PHONEPE, NOON + 15 * HOUR)
    assertEquals(2, w.openPairs().size)
    val before = w.snapshot()
    val j = w.same(a, c) as Decided.Joined
    assertEquals(listOf(a.txId!! to b.txId!!), w.openPairs())
    w.ledger.undoJoin(j.joinId)
    assertEquals(before, w.snapshot())
  }

  @Test fun `a question that can no longer be true goes away`() {
    val w = World()
    val s1 = w.alert("VM-SBIUPI", NOON, r1)
    w.alert("VM-SBIUPI", NOON + MIN, r2)
    val n1 = w.alert(GPAY, NOON + 1)
    val n2 = w.alert(GPAY, NOON + MIN + 1)
    w.same(s1, n1)
    // s1 already has its GPay alert, so the other GPay alert can't be s1 as well
    assertTrue(w.openPairs().none { it.first == s1.txId && it.second == n2.txId })
    assertEquals(1, w.openPairs().size)
  }

  @Test fun `his Different answer still holds after a join`() {
    val w = World()
    val s = w.alert("VM-SBIUPI", NOON, r1)
    val n = w.alert(GPAY, NOON + MIN)
    val b = w.alert(BANKAPP, NOON + 2 * MIN)
    w.ledger.decidePair(s.txId!!, n.txId!!, false)
    w.same(n, b, keep = b)
    // b is n, and n is not s
    assertTrue(w.openPairs().isEmpty())
    assertEquals(100000L, w.total())
    w.alert(GMAIL, NOON + 3 * MIN, r1)
    assertTrue(w.openPairs().isEmpty())
    assertEquals(100000L, w.total())
  }

  @Test fun `an app alert updated with the ref number is joined to the SMS with it`() {
    val w = World()
    w.alert(GPAY, NOON, key = "k", text = "Paid")
    w.alert("VM-SBIUPI", NOON + MIN, r1)
    w.alert(GPAY, NOON, r1, key = "k", text = "Paid. UPI ref $r1")
    assertEquals(1L, w.rows())
    assertEquals(50000L, w.total())
    assertTrue(w.openPairs().isEmpty())
  }

  @Test fun `a hand edit on either payment survives the join`() {
    val w = World()
    val a = w.alert("VM-SBIUPI", NOON, r1)
    val b = w.alert(GPAY, NOON + MIN)
    w.db.exec("UPDATE transactions SET status='DONE' WHERE id=?", a.txId)
    w.answer(b.txId!!, amount = 20000)
    val j = w.same(a, b) as Decided.Joined
    assertEquals(20000L, w.tx(j.keepId).l("amount_paise"))

    val v = World()
    val c = v.alert("VM-SBIUPI", NOON, r1)
    val d = v.alert(GPAY, NOON + MIN)
    v.answer(c.txId!!, amount = 20000)
    v.answer(d.txId!!, amount = 30000)
    assertEquals(Decided.Conflict(listOf("amount")), v.same(c, d))
  }

  // ------------------------------------------------------------ undo

  @Test fun `joins can be undone in any order`() {
    for (order in listOf(listOf(0, 1), listOf(1, 0))) for (keepLast in listOf(true, false)) {
      val w = World()
      val a = w.alert("VM-SBIUPI", NOON, r1)
      val b = w.alert(GPAY, NOON + MIN)
      val c = w.alert(BANKAPP, NOON + 2 * MIN, acct = "1111")
      w.answer(b.txId!!, splits = listOf(Split("Fake Friend", 20000)))
      w.answer(c.txId!!, splits = listOf(Split("Fake Friend", 20000)))
      val before = w.snapshot()
      w.same(a, b, keep = a)
      w.same(a, c, keep = if (keepLast) c else a)
      assertEquals(1L, w.rows())
      for (n in order) {
        val j = w.db.query("SELECT id, drop_id FROM joins WHERE undone_at IS NULL ORDER BY id").let { it[minOf(n, it.size - 1)] }
        assertTrue(w.ledger.undoJoin(j.l("id")!!))
        assertEquals("every payment has its alert", 0L, w.count("SELECT COUNT(*) FROM payments p WHERE NOT EXISTS (SELECT 1 FROM evidence e WHERE e.tx_id=p.id)"))
        assertEquals(50000L, w.total())
        assertEquals(20000L, w.count("SELECT COALESCE(SUM(amount_paise-paid_paise),0) FROM owed WHERE origin_tx_id IN (SELECT id FROM payments WHERE held=0)"))
      }
      assertEquals("order $order keepLast $keepLast", before.joinToString("\n"), w.snapshot().joinToString("\n"))
    }
  }

  @Test fun `undoing a join takes along a later alert that belongs to the other payment`() {
    val w = World()
    val n = w.alert(GPAY, NOON)
    val s = w.alert("VM-SBIUPI", NOON + MIN, r1)
    val j = w.same(n, s, keep = n) as Decided.Joined
    val late = w.alert(BANKAPP, NOON + 2 * MIN, r1)
    assertEquals(Kind.JOINED, late.kind)
    w.ledger.undoJoin(j.joinId)
    assertEquals(s.txId, w.db.long("SELECT tx_id FROM evidence WHERE id=?", late.evidenceId))
  }

  @Test fun `splitting off an alert he joined himself is the same as undoing that join`() {
    val w = World()
    val s = w.alert("VM-SBIUPI", NOON, r1)
    val n = w.alert(GPAY, NOON + MIN)
    w.same(s, n)
    assertEquals(n.txId, w.ledger.separate(n.evidenceId!!))
    assertEquals(2L, w.rows())
    assertEquals(100000L, w.total())
    assertTrue(w.openPairs().isEmpty())
  }

  // ------------------------------------------------------------ order

  @Test fun `a number that arrives late gives the same result as one that arrives early`() {
    val alerts = listOf<(World) -> Unit>(
      { it.alert("VM-SBIUPI", NOON, r1) },
      { it.alert(BANKAPP, NOON + MIN, r1) },
      { it.alert(BANKAPP, NOON + 2 * MIN) },
      { it.alert(GPAY, NOON + 24 * HOUR + 30 * SEC) },
    )
    val seen = HashSet<Pair<Long, Int>>()
    for (order in permutations(alerts.indices.toList())) {
      val w = World()
      for (i in order) alerts[i](w)
      seen.add(w.total() to w.openPairs().size)
    }
    assertEquals(setOf(100000L to 2), seen)
  }

  private fun <T> permutations(x: List<T>): List<List<T>> =
    if (x.size <= 1) listOf(x) else x.indices.flatMap { i -> permutations(x - x[i]).map { listOf(x[i]) + it } }

  /** Real payments with any mix of alerts, in any order; then he answers every question truthfully. */
  @Test fun `truthful answers always end at the real payments, whatever the order`() {
    val random = java.util.Random(Integer.getInteger("seed", 5).toLong())
    repeat(Integer.getInteger("rounds", 40)) { round ->
      val n = 1 + random.nextInt(4)
      val sources = listOf("VM-SBIUPI", GPAY, PHONEPE, BANKAPP)
      val alerts = mutableListOf<Pair<Int, (World) -> Outcome>>()
      for (p in 0 until n) {
        val at = NOON + random.nextInt(50) * HOUR / 2
        val ref = "70000000010$p"
        val acct = if (random.nextBoolean()) "1111" else "2222"
        val from = sources.filter { random.nextInt(3) > 0 }.ifEmpty { listOf(GPAY) }
        for ((k, f) in from.withIndex()) {
          val withRef = if (f == "VM-SBIUPI" || random.nextInt(4) == 0) ref else null
          val withAcct = if (f == BANKAPP || f == "VM-SBIUPI") acct else null
          alerts.add(p to { w -> w.alert(f, at + k * MIN + p, withRef, withAcct) })
        }
      }
      var firstTotal = -1L
      repeat(4) {
        val w = World()
        val belongs = HashMap<Long, Int>()
        val order = alerts.indices.shuffled(random)
        for (i in order) { val o = alerts[i].second(w); belongs[o.evidenceId!!] = alerts[i].first }
        val total = w.total()
        if (firstTotal < 0) firstTotal = total
        assertEquals("round $round: the order changed the total", firstTotal, total)
        assertTrue("round $round: more counted than paid", total <= n * 50000L)
        for (i in order) alerts[i].second(w)
        assertEquals("round $round: replay", total, w.total())
        fun truth(tx: Long) = belongs[w.db.long("SELECT id FROM evidence WHERE tx_id=? LIMIT 1", tx)!!]
        while (true) {
          val open = w.openPairs()
          if (open.isEmpty()) break
          val (a, b) = open[random.nextInt(open.size)]
          w.ledger.decidePair(a, b, truth(a) == truth(b))
        }
        assertEquals("round $round: after his answers", n * 50000L, w.total())
        assertEquals(n.toLong(), w.rows())
        // everything undone again, in any order, is where it started
        while (true) {
          val js = w.db.query("SELECT id FROM joins WHERE undone_at IS NULL AND drop_id IS NOT NULL").map { it.l("id")!! }
          if (js.isEmpty()) break
          w.ledger.undoJoin(js[random.nextInt(js.size)])
          assertEquals(0L, w.count("SELECT COUNT(*) FROM payments p WHERE NOT EXISTS (SELECT 1 FROM evidence e WHERE e.tx_id=p.id)"))
        }
      }
    }
  }

  /** Any mix of alerts, answers (right or wrong), edits, splits, repayments, deletes and undos. */
  @Test fun `whatever he taps, nothing is lost, orphaned or counted by a replay`() {
    val random = java.util.Random(Integer.getInteger("seed", 5).toLong())
    repeat(Integer.getInteger("rounds", 40)) { round ->
      val w = World()
      val arrived = mutableListOf<() -> Unit>()
      val sources = listOf("VM-SBIUPI", "VM-ICICIB", GPAY, PHONEPE, BANKAPP)
      fun live() = w.db.query("SELECT id FROM payments ORDER BY id").map { it.l("id")!! }
      val log = mutableListOf<String>()
      repeat(40) { step ->
        val ids = live()
        val pairs = w.openPairs()
        when (random.nextInt(9)) {
          0, 1, 2 -> {
            val from = sources[random.nextInt(sources.size)]
            val at = NOON + random.nextInt(60) * HOUR
            val ref = if (random.nextBoolean()) "70000000010${random.nextInt(4)}" else null
            val acct = if (random.nextInt(3) == 0) listOf("1111", "2222")[random.nextInt(2)] else null
            val type = if (random.nextInt(6) == 0) TxType.REFUND else TxType.DEBIT
            val key = "$from|${random.nextInt(3)}"
            val text = if (random.nextBoolean()) "same words" else "words $step $ref"
            log.add("alert $from ref=$ref acct=$acct $type at=${(at - NOON) / HOUR}")
            val again: () -> Unit = { w.alert(from, at, ref, acct, type = type, key = key, text = text) }
            again()
            arrived.add(again)
          }
          3, 4 -> if (pairs.isNotEmpty()) {
            val (a, b) = pairs[random.nextInt(pairs.size)]
            val same = random.nextInt(3) > 0
            log.add("decide $a $b $same")
            w.ledger.decidePair(a, b, same, if (random.nextBoolean()) a else b)
          }
          5 -> if (ids.isNotEmpty()) {
            val id = ids[random.nextInt(ids.size)]
            log.add("answer $id")
            w.answer(id, splits = if (random.nextBoolean()) listOf(Split("Fake Friend", 1000L * (1 + random.nextInt(5)))) else emptyList(), amount = if (random.nextInt(4) == 0) 40000 else null)
          }
          6 -> if (ids.isNotEmpty() && random.nextInt(3) == 0) { val id = ids[random.nextInt(ids.size)]; log.add("delete $id"); w.ledger.answers.delete(id) }
            else { log.add("settle"); w.ledger.answers.settle("THEY_OWE", "Fake Friend", 500, null, NOON) }
          7 -> {
            val js = w.db.query("SELECT id FROM joins WHERE undone_at IS NULL AND drop_id IS NOT NULL").map { it.l("id")!! }
            if (js.isNotEmpty()) { val j = js[random.nextInt(js.size)]; log.add("undo $j"); assertTrue(w.ledger.undoJoin(j)) }
          }
          8 -> {
            val es = w.db.query("SELECT id FROM evidence WHERE tx_id IS NOT NULL").map { it.l("id")!! }
            if (es.isNotEmpty() && random.nextInt(3) == 0) { val e = es[random.nextInt(es.size)]; log.add("separate $e"); w.ledger.separate(e) }
          }
        }
        val where = "round $round after\n${log.joinToString("\n")}"
        assertEquals("a payment without an alert, $where", 0L, w.count("SELECT COUNT(*) FROM payments p WHERE NOT EXISTS (SELECT 1 FROM evidence e WHERE e.tx_id=p.id)"))
        assertEquals("an alert under a joined payment, $where", 0L, w.count("SELECT COUNT(*) FROM evidence e JOIN transactions t ON t.id=e.tx_id WHERE t.merged_into IS NOT NULL"))
        assertEquals("a question about a joined payment, $where", 0L, w.count("SELECT COUNT(*) FROM pairs p JOIN transactions t ON t.id IN (p.tx_a,p.tx_b) WHERE p.status='OPEN' AND t.merged_into IS NOT NULL"))
        assertEquals("money owed for a joined payment, $where", 0L, w.count("SELECT COUNT(*) FROM owed o JOIN transactions t ON t.id=o.origin_tx_id WHERE t.merged_into IS NOT NULL"))
        assertEquals("more repaid than was paid back, $where", 0L, w.count("SELECT COUNT(*) FROM owed o WHERE paid_paise > (SELECT COALESCE(SUM(amount_paise),0) FROM owed_payments WHERE owed_id=o.id)"))
      }
      val before = Triple(w.total(), w.total("REFUND"), w.rows())
      for (a in arrived) a()
      assertEquals("replay, round $round\n${log.joinToString("\n")}", before, Triple(w.total(), w.total("REFUND"), w.rows()))
    }
  }

  // ------------------------------------------------------------ import undo

  @Test fun `undoing a scan also takes back a scanned message he joined to a live payment`() {
    val w = World()
    val live = w.notif(paid("45", "Fake Tea"), NOON)
    val store = HistoryStore(w.db)
    val id = store.startImport(1)
    store.processBatch(id, listOf(SmsMsg(1, "VM-SBIUPI", sbi("45.00", "FAKE TEA", r1), NOON + MIN, dateSent = NOON + MIN)))
    store.finishScan(id)
    store.commit(id, null)
    val (a, b) = w.openPairs().single()
    w.ledger.decidePair(a, b, true)
    assertEquals(r1, w.tx(live.txId!!).s("upi_ref"))
    store.undo(id)
    assertEquals(null, w.tx(live.txId!!).s("upi_ref"))
    assertEquals(1L, w.count("SELECT COUNT(*) FROM transactions"))
    assertEquals(4500L, w.total())
    assertEquals(0L, w.count("SELECT COUNT(*) FROM joins WHERE undone_at IS NULL"))
  }
}

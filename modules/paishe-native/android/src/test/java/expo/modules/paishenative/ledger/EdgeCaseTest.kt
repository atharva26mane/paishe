package expo.modules.paishenative.ledger

import expo.modules.paishenative.history.l
import expo.modules.paishenative.history.one
import expo.modules.paishenative.history.s
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** His 21 cases (Jan 1), one or more tests each, numbered as he numbered them. All data invented. */
class EdgeCaseTest {
  private val ref = "700000000001"
  private val sms = sbi("45.00", "FAKE TEA", ref)
  private val app = paid("45", "Fake Tea")
  private val gaps = listOf(0L, SEC, MIN, 3 * MIN + SEC, 10 * MIN, 2 * HOUR, 23 * HOUR)

  @Test fun `1 SMS then app alert at any delay is counted once and asked`() {
    for (gap in gaps) {
      val w = World()
      w.sms(sms, NOON)
      val late = w.notif(app, NOON + gap)
      assertEquals("gap $gap", Kind.ASK, late.kind)
      assertEquals("gap $gap", 4500L, w.total())
      assertEquals("gap $gap", 4500L, w.underReview())
    }
  }

  @Test fun `1 reverse - app alert then SMS at any delay`() {
    for (gap in gaps) {
      val w = World()
      w.notif(app, NOON)
      assertEquals("gap $gap", Kind.ASK, w.sms(sms, NOON + gap).kind)
      assertEquals("gap $gap", 4500L, w.total())
    }
  }

  @Test fun `1 answering Same joins them, Different counts both, and neither is asked again`() {
    val w = World()
    w.sms(sms)
    w.notif(app, NOON + 2 * HOUR)
    val (a, b) = w.openPairs().single()
    assertTrue(w.ledger.decidePair(a, b, same = true) is Decided.Joined)
    assertEquals(1L, w.rows())
    assertEquals(4500L, w.total())
    assertEquals(0L, w.underReview())
    // the same two alerts again: nothing changes
    w.sms(sms)
    w.notif(app, NOON + 2 * HOUR)
    assertEquals(1L, w.rows())
    assertTrue(w.openPairs().isEmpty())

    val v = World()
    v.sms(sms)
    v.notif(app, NOON + MIN)
    val (c, d) = v.openPairs().single()
    v.ledger.decidePair(c, d, same = false)
    assertEquals(9000L, v.total())
    v.notif(app, NOON + MIN)
    assertTrue(v.openPairs().isEmpty())
    assertEquals(9000L, v.total())
  }

  @Test fun `2 the same second`() {
    val w = World()
    w.notif(app, NOON)
    w.sms(sms, NOON)
    assertEquals(4500L, w.total())
    assertEquals(1, w.openPairs().size)
  }

  /** Runs the alerts in every order given and checks the total each time, and again after replaying them all. */
  private fun everyOrder(alerts: List<(World) -> Unit>, orders: Int, expected: Long) {
    val random = java.util.Random(7)
    repeat(orders) { n ->
      val w = World()
      val order = alerts.indices.toMutableList().also { java.util.Collections.shuffle(it, random) }
      for (i in order) alerts[i](w)
      assertEquals("order $order", expected, w.total())
      val rows = w.rows()
      for (i in order) alerts[i](w)
      assertEquals("replayed, order $order", expected, w.total())
      assertEquals("replay adds nothing, order $order", rows, w.rows())
    }
  }

  private fun teaAlerts(): List<(World) -> Unit> = listOf(
    { w -> w.sms(sbi("20.00", "FAKE TEA", "700000000011"), NOON) },
    { w -> w.sms(sbi("20.00", "FAKE TEA", "700000000012"), NOON + MIN) },
    { w -> w.notif(paid("20", "Fake Tea"), NOON + 2 * SEC) },
    { w -> w.notif(paid("20", "Fake Tea"), NOON + MIN + 2 * SEC) },
  )

  @Test fun `3 two real teas a minute apart, four alerts mixed up`() = everyOrder(teaAlerts(), 40, 4000L)

  @Test fun `3 answering Same for each ends with exactly the two teas`() {
    val w = World()
    teaAlerts().forEach { it(w) }
    var guard = 0
    while (w.openPairs().isNotEmpty() && guard++ < 10) {
      val (a, b) = w.openPairs().first()
      w.ledger.decidePair(a, b, same = true)
    }
    assertEquals(2L, w.rows())
    assertEquals(4000L, w.total())
    assertEquals(0L, w.underReview())
  }

  @Test fun `4 two teas where one SMS never arrives`() = everyOrder(
    listOf(
      { w -> w.sms(sbi("20.00", "FAKE TEA", "700000000011"), NOON) },
      { w -> w.notif(paid("20", "Fake Tea"), NOON + 2 * SEC) },
      { w -> w.notif(paid("20", "Fake Tea"), NOON + MIN) },
    ),
    6, 4000L,
  )

  @Test fun `5 the same amount to two people is shown side by side and counts twice once he says so`() {
    val w = World()
    w.sms(sbi("100.00", "ASHA DEMO", ref), NOON)
    val other = w.notif(paid("100", "Bharat Demo"), NOON + MIN)
    assertEquals(Kind.ASK, other.kind)
    val (a, b) = w.openPairs().single()
    assertEquals(setOf("ASHA DEMO", "Bharat Demo"), setOf(w.tx(a).s("merchant"), w.tx(b).s("merchant")))
    w.ledger.decidePair(a, b, same = false)
    assertEquals(20000L, w.total())
  }

  private fun fourAlerts(): List<(World) -> Unit> = listOf(
    { w -> w.sms(sms, NOON) },
    { w -> w.notif(app, NOON + SEC) },
    { w -> w.notif("₹45.00 debited from A/c XX1111. Paid to FAKE TEA", NOON + 2 * SEC, BANKAPP) },
    { w -> w.notif("Transaction alert: Rs 45.00 debited from A/c XX1111", NOON + 3 * MIN, GMAIL) },
  )

  @Test fun `6 one payment with SMS, UPI app, bank app and email alerts`() = everyOrder(fourAlerts(), 30, 4500L)

  @Test fun `6 and they can all be joined into one`() {
    val w = World()
    fourAlerts().forEach { it(w) }
    var guard = 0
    while (w.openPairs().isNotEmpty() && guard++ < 10) {
      val (a, b) = w.openPairs().first()
      assertTrue(w.ledger.decidePair(a, b, same = true) is Decided.Joined)
    }
    assertEquals(1L, w.rows())
    assertEquals(4L, w.count("SELECT COUNT(*) FROM evidence WHERE tx_id IN (SELECT id FROM payments)"))
  }

  @Test fun `7 a notification updated, posted again, or read again after a restart`() {
    val w = World()
    w.notif(app, NOON, key = "k1", whenAt = NOON)
    // the same words, posted again
    assertEquals(Kind.REPEAT, w.notif(app, NOON + 3 * SEC, key = "k1", whenAt = NOON).kind)
    // read again from the shade hours later (same key and time stamp)
    assertEquals(Kind.REPEAT, w.notif(app, NOON + 30 * HOUR, key = "k1", whenAt = NOON).kind)
    // updated with more words
    assertEquals(Kind.REPEAT, w.notif("$app. Tap to see details", NOON + MIN, key = "k1", whenAt = NOON).kind)
    assertEquals(1L, w.rows())
    assertEquals(4500L, w.total())
  }

  @Test fun `7 a reposted notification with a new time stamp is asked about, never guessed`() {
    val w = World()
    w.notif(app, NOON, key = "k1", whenAt = NOON)
    assertEquals(Kind.ASK, w.notif(app, NOON + 10 * MIN, key = "k1", whenAt = NOON + 10 * MIN).kind)
    assertEquals(4500L, w.total())
  }

  @Test fun `8 pending then success, pending then failed, debited then reversed`() {
    val w = World()
    w.notif("Payment of ₹500 to Fake Shop is processing", NOON)
    w.notif("Payment of ₹500 to Fake Shop was successful", NOON + 20 * SEC)
    assertEquals(50000L, w.total())
    assertEquals(1L, w.rows())

    val f = World()
    f.notif("Payment of ₹500 to Fake Shop is processing", NOON)
    f.notif("Payment of ₹500 to Fake Shop failed", NOON + 20 * SEC)
    assertEquals(0L, f.total())

    val r = World()
    r.sms(sms, NOON)
    r.sms("Dear Customer, Rs.45.00 reversed to your A/C X1111 on 12Jan27 for failed UPI txn Ref $ref -SBI", NOON + HOUR)
    assertEquals(0L, r.total("DEBIT"))
    assertEquals(0L, r.total("REFUND"))
    // deleting the refund half puts the payment back into the total
    val refund = r.db.one("SELECT id FROM transactions WHERE type='REFUND'")!!.l("id")!!
    r.ledger.answers.delete(refund)
    assertEquals(4500L, r.total("DEBIT"))
  }

  @Test fun `9 SBI to ICICI is a debit and a credit, never one payment`() {
    val w = World()
    w.sms(sbi("5000.00", "FAKE SELF", ref), NOON)
    w.sms("Dear Customer, Acct XX222 is credited with Rs 5000.00 on 12-Jan-27 from FAKE SELF. UPI:$ref-ICICI Bank.", NOON + SEC, from = "AD-ICICIB")
    assertEquals(2L, w.rows())
    assertTrue(w.openPairs().isEmpty())
    assertEquals(500000L, w.total("DEBIT"))
    assertEquals(500000L, w.total("CREDIT"))
  }

  @Test fun `10 a refund or cashback of the same amount is not the payment`() {
    val w = World()
    w.sms(sms, NOON)
    w.notif("You received ₹45 cashback", NOON + MIN)
    assertEquals(2L, w.rows())
    assertTrue(w.openPairs().isEmpty())
    assertEquals(4500L, w.total("DEBIT"))
    assertEquals(4500L, w.total("CREDIT"))
  }

  @Test fun `11 monthly autopay of the same amount stays one payment a month`() {
    val w = World()
    w.sms(sbi("149.00", "FAKEFLIX", "700000000021"), NOON)
    w.sms(sbi("149.00", "FAKEFLIX", "700000000022"), NOON + 31 * 24 * HOUR)
    assertEquals(29800L, w.total())
    assertTrue(w.openPairs().isEmpty())
  }

  @Test fun `12 UPI Lite top-up is not spending, paying with it is`() {
    val w = World()
    w.sms("Dear UPI user A/C X1111 debited by 500.00 on date 12Jan27 for UPI LITE top up Refno 700000000031 -SBI", NOON)
    w.notif("Paid ₹20 to Fake Tea using UPI Lite", NOON + HOUR, PHONEPE)
    assertEquals(2000L, w.total())
  }

  @Test fun `13 a cash entry or typed entry, then a late alert`() {
    val w = World()
    val id = w.ledger.answers.addManual(expo.modules.paishenative.logic.TxType.DEBIT, 4500, "Fake Tea", NOON, null, NOON)
    w.answer(id)
    assertEquals(Kind.ASK, w.sms(sms, NOON + 10 * MIN).kind)
    assertEquals(4500L, w.total())
    // the typed one, which he filled in, is the one that counts
    assertEquals(0L, w.tx(id).l("held"))
  }

  @Test fun `15 an edited payment is still recognised, a deleted one never comes back by itself`() {
    val w = World()
    val id = w.sms(sms, NOON).txId!!
    w.answer(id, amount = 100)
    assertEquals(Kind.REPEAT, w.sms(sms, NOON).kind)
    assertEquals(100L, w.total())

    val d = World()
    val gone = d.sms(sms, NOON).txId!!
    d.ledger.answers.delete(gone)
    assertEquals(Kind.REPEAT, d.sms(sms, NOON).kind)
    // another alert with the same number: filed under the deleted one
    assertEquals(Kind.JOINED, d.notif("$app. UPI Ref No $ref", NOON + MIN).kind)
    assertEquals(0L, d.total())
    // an alert without proof: held and asked, not counted
    val late = d.notif(app, NOON + 2 * MIN, PHONEPE)
    assertEquals(Kind.ASK, late.kind)
    assertTrue(late.deletedMatch)
    assertEquals(0L, d.total())
    d.ledger.decidePair(gone, late.txId!!, same = true)
    assertEquals(0L, d.total())
    assertEquals(0L, d.rows())
  }

  @Test fun `16 joining a payment with a split and money owed counts nothing twice`() {
    val w = World()
    val a = w.sms(sms, NOON).txId!!
    val b = w.notif(app, NOON + MIN).txId!!
    w.answer(a, splits = listOf(Split("Fake Friend", 2000)))
    w.answer(b, splits = listOf(Split("Fake Friend", 2000)))
    val before = w.count("SELECT COALESCE(SUM(amount_paise - paid_paise),0) FROM owed WHERE origin_tx_id IN (SELECT id FROM payments WHERE held=0)")
    assertEquals(2000L, before)
    val done = w.ledger.decidePair(a, b, same = true)
    assertTrue(done.toString(), done is Decided.Joined)
    assertEquals(2000L, w.count("SELECT COALESCE(SUM(amount_paise - paid_paise),0) FROM owed"))
    assertEquals(4500L, w.total())
  }

  @Test fun `16 details that disagree are asked, not guessed`() {
    val w = World()
    val a = w.sms(sms, NOON).txId!!
    val b = w.notif(app, NOON + MIN).txId!!
    w.answer(a, category = "Food")
    w.answer(b, category = "Travel")
    val ask = w.ledger.decidePair(a, b, same = true)
    assertTrue(ask is Decided.Conflict)
    assertEquals(2L, w.rows())
    w.ledger.decidePair(a, b, same = true, keepId = b)
    assertEquals(w.category("Travel"), w.tx(b).l("category_id"))
    assertEquals(1L, w.rows())
  }

  @Test fun `17 paid before midnight, alert after it`() {
    val w = World()
    // 13 Jan 00:04 India time; the SMS says the 12th
    val afterMidnight = NOON + 12 * HOUR + 4 * MIN
    val id = w.sms(sbi("45.00", "FAKE TEA", ref, date = "12Jan27"), afterMidnight).txId!!
    val day = java.time.Instant.ofEpochMilli(w.tx(id).l("occurred_at")!!).atZone(java.time.ZoneId.of("Asia/Kolkata")).toLocalDate()
    assertEquals("2027-01-12", day.toString())
  }

  @Test fun `18 alerts stored but not processed are finished later, none lost`() {
    val w = World()
    // the app was killed right after storing these
    w.ledger.record(Alert(expo.modules.paishenative.logic.Sources.SMS, "VM-SBIUPI", sms, receivedAt = NOON, sentAt = NOON))
    w.ledger.record(Alert(expo.modules.paishenative.logic.Sources.NOTIFICATION, GPAY, app, receivedAt = NOON, sentAt = NOON, postKey = "k"))
    assertEquals(0L, w.rows())
    // the SMS handed over again is not stored twice, and is processed now
    assertEquals(Kind.NEW, w.sms(sms, NOON).kind)
    for (id in w.ledger.unfinished()) w.ledger.process(id)
    assertEquals(2L, w.count("SELECT COUNT(*) FROM evidence"))
    assertEquals(4500L, w.total())
    assertTrue(w.ledger.unfinished().isEmpty())
  }

  @Test fun `18 a burst of the same alerts`() {
    val w = World()
    repeat(5) { w.sms(sms, NOON); w.notif(app, NOON, key = "k", whenAt = NOON) }
    assertEquals(4500L, w.total())
    assertEquals(2L, w.count("SELECT COUNT(*) FROM evidence"))
  }

  @Test fun `19 names written differently and amounts written differently`() {
    val w = World()
    w.sms(sbi("1,00,000.00", "SWIGGY", ref), NOON)
    val other = w.notif("Paid ₹100000 to Swiggy Ltd. UPI Ref No $ref", NOON + MIN)
    assertEquals(Kind.JOINED, other.kind)
    assertEquals(10000000L, w.total())
    w.sms(sbi("45", "FAKE TEA", "700000000041"), NOON + HOUR)
    assertEquals(Kind.JOINED, w.notif("Paid ₹45.00 to Fake Tea. UPI Ref No 700000000041", NOON + HOUR).kind)
    assertEquals(2L, w.rows())
  }

  @Test fun `20 OTP, offer, money request, will be debited and a fake credit`() {
    val w = World()
    w.sms("456789 is your OTP for a UPI payment of Rs 500. Do not share it -SBI", NOON)
    w.sms("Get up to Rs 500 cashback on your next payment. Offer ends soon!", NOON + SEC, from = "VK-FAKEAD")
    w.sms("FAKE PERSON has requested money of Rs 500 from you via UPI", NOON + 2 * SEC)
    w.sms("ICICI Bank Acct XX222 will be debited for Rs 500.00 on 25-Jan-27", NOON + 3 * SEC, from = "AD-ICICIB")
    w.sms("Rs 2500 credited to your account from FAKEWIN", NOON + 4 * SEC, from = "JD-WINBIG")
    assertEquals(0L, w.total("DEBIT"))
    assertEquals(0L, w.total("CREDIT"))
    // the OTP's digits are not kept
    assertEquals(0L, w.count("SELECT COUNT(*) FROM evidence WHERE raw_text LIKE '%456789%'"))
    // every message is in the log with what was decided
    assertEquals(5L, w.count("SELECT COUNT(*) FROM evidence"))
  }

  @Test fun `21 scanning old messages after the same alerts came in live adds nothing`() {
    val w = World()
    w.sms(sms, NOON)
    w.notif(app, NOON + MIN)
    val history = expo.modules.paishenative.history.HistoryStore(w.db)
    fun scan(): expo.modules.paishenative.history.CommitResult {
      val id = history.startImport(1)
      history.processBatch(id, listOf(expo.modules.paishenative.history.SmsMsg(1, "VM-SBIUPI", sms, NOON + 2 * SEC, dateSent = NOON)))
      history.finishScan(id)
      return history.commit(id, null)
    }
    assertEquals(0, scan().imported)
    assertEquals(4500L, w.total())
  }

  // ---------------------------------------------------------------- always

  @Test fun `join then undo puts everything back exactly`() {
    val w = World()
    val a = w.sms(sms, NOON).txId!!
    val b = w.notif("Paid ₹45 to Fake Tea Stall", NOON + MIN).txId!!
    w.answer(a, splits = listOf(Split("Fake Friend", 2000)))
    w.answer(b, splits = listOf(Split("Fake Friend", 1500)), note = "with friend")
    val before = w.snapshot()
    val joined = w.ledger.decidePair(a, b, same = true, keepId = a) as Decided.Joined
    assertTrue(before != w.snapshot())
    assertTrue(w.ledger.undoJoin(joined.joinId))
    assertEquals(before.joinToString("\n"), w.snapshot().joinToString("\n"))
  }

  @Test fun `an alert joined by its number can be split off again`() {
    val w = World()
    w.sms(sms, NOON)
    val joined = w.notif("Paid ₹45 to Fake Tea. UPI Ref No $ref", NOON + MIN)
    assertEquals(Kind.JOINED, joined.kind)
    val id = w.ledger.separate(joined.evidenceId!!)
    assertNotNull(id)
    assertEquals(9000L, w.total())
    assertTrue(w.openPairs().isEmpty())
  }

  @Test fun `random mixes of real payments and late or missing alerts give the right total`() {
    val random = java.util.Random(11)
    repeat(60) { round ->
      val alerts = mutableListOf<(World) -> Unit>()
      var expected = 0L
      val amounts = listOf("20", "45", "149")
      repeat(1 + random.nextInt(4)) { i ->
        val amount = amounts[random.nextInt(amounts.size)]
        // days apart, so different payments never look alike
        val at = NOON + i * 72 * HOUR
        val number = "7000000${round}0$i"
        expected += amount.toLong() * 100
        val which = 1 + random.nextInt(3)
        if (which and 1 != 0) alerts.add { w -> w.sms(sbi("$amount.00", "FAKE SHOP", number), at) }
        if (which and 2 != 0) alerts.add { w -> w.notif(paid(amount, "Fake Shop"), at + random.nextInt(20) * HOUR, GPAY, key = "n$round-$i", whenAt = at) }
      }
      val w = World()
      for (a in alerts.indices.toList().shuffled(random)) alerts[a](w)
      // the notification's own time decides its key, so replaying gives the very same alerts
      assertEquals("round $round", expected, w.total())
    }
  }

  @Test fun `a name typed in Needs review is kept and nothing else changes`() {
    val w = World()
    val id = w.sms("Dear Customer, Your A/C XXXXX1111 has a debit by transfer of Rs 1,250.00 on 12Jan27. -SBI").txId!!
    val before = w.tx(id)
    assertTrue(w.ledger.answers.setName(id, "Fake Landlord"))
    val now = w.tx(id)
    assertEquals("Fake Landlord", now["merchant"])
    assertEquals("fake landlord", now["name_key"])
    val may = setOf("merchant", "name_key", "user_edited", "updated_at")
    assertEquals(before - may, now - may)
    w.ledger.answers.delete(id)
    assertTrue(!w.ledger.answers.setName(id, "Too Late"))
  }

  @Test fun `the export hides names, account digits and ref numbers`() {
    val w = World()
    w.sms(sms, NOON)
    w.notif("Paid ₹45 to Secretperson. UPI Ref No $ref", NOON + MIN)
    val out = AlertExport.text(w.db)
    for (secret in listOf(ref, "1111", "FAKE TEA", "Secretperson", "secretperson")) assertTrue("$secret leaked:\n$out", !out.contains(secret))
    assertTrue(out, out.contains("ref ref1") && out.contains("same ref number"))
  }

  @Test fun `settling pays what he is shown, not the split of a payment under review`() {
    val w = World()
    // an old double: both filled in with the same split, the one under review from an earlier minute
    w.notif(paid("90", "Fake Cinema"), NOON)
    w.sms(sbi("90.00", "FAKE CINEMA", "700000000071"), NOON + 5 * MIN)
    for (id in 1L..2L) w.answer(id, splits = listOf(Split("Fake Friend", 3000)))
    val held = w.count("SELECT id FROM transactions WHERE held=1")
    w.db.exec("UPDATE owed SET created_at=CASE origin_tx_id WHEN ? THEN 1 ELSE 2 END", held)
    assertEquals(3000L, w.ledger.answers.settle("THEY_OWE", "fake friend", 3000, null, NOON + HOUR))
    assertEquals(0L, w.count("SELECT SUM(amount_paise-paid_paise) FROM owed WHERE origin_tx_id<>?", held))
  }
}

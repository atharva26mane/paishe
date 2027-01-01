package expo.modules.paishenative.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Calendar

/** One test per detection bug (ids as in the bug list). Every message, name, account and ref is invented. */
class ParserBugTest {
  private val sms = Sources.SMS
  private val app = Sources.NOTIFICATION
  private val sbi = "VM-SBIUPI"

  private fun day(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0): Long =
    Calendar.getInstance().apply { clear(); set(y, m - 1, d, h, min) }.timeInMillis

  private val now = day(2026, 12, 24, 10)
  private fun read(t: String, src: String = sms, from: String = sbi, at: Long = now) = TxParser.classify(t, from, src, at)
  private fun tx(t: String, src: String = sms, from: String = sbi, at: Long = now): ParsedTx =
    (read(t, src, from, at) as? ParseResult.Tx)?.tx ?: throw AssertionError("not a payment: ${read(t, src, from, at)} <- $t")

  private fun ignored(reason: String, vararg texts: String, src: String = sms) {
    for (t in texts) assertEquals(t, ParseResult.Ignored(reason), read(t, src))
  }
  private fun review(vararg texts: String, src: String = sms, from: String = sbi) {
    for (t in texts) assertEquals(t, ParseResult.Unrecognized, read(t, src, from))
  }
  private fun expect(t: String, type: TxType, amount: String, src: String = sms, role: String? = null): ParsedTx {
    val p = tx(t, src)
    assertEquals(t, type, p.type)
    assertEquals(t, TxParser.toPaise(amount), p.amountPaise)
    assertEquals(t, role, p.suggestedRole)
    return p
  }

  // ---------------- references ----------------

  @Test fun `M3 an app transaction id is never a bank ref`() {
    val p = tx("Paid ₹45 to Fake Tea. Transaction ID: 700000000123", app)
    assertNull(p.upiRef)
    assertNull(p.refKind)
    assertEquals("700000000123", p.appTxnId)
    assertEquals("T2612210001234567890123", tx("Paid ₹45 to Fake Tea. Transaction ID: T2612210001234567890123", app).appTxnId)
    val both = tx("Paid ₹45 to Fake Tea. UTR: 700000000001. Txn ID T2612210001234567", app)
    assertEquals("700000000001", both.upiRef)
    assertEquals("T2612210001234567", both.appTxnId)
  }

  @Test fun `M3 UPI transaction ID stays a bank ref`() {
    val p = tx("Paid ₹45 to Fake Tea. UPI transaction ID: 700000000001", app)
    assertEquals("700000000001", p.upiRef)
    assertEquals("UTR", p.refKind)
    assertNull(p.appTxnId)
  }

  @Test fun `M4 a phone number in a UPI id is not a ref`() {
    for (t in listOf("to UPI 9000000001@testbank on 21Dec26", "to VPA 900000000123@testbank", "to UPI 9000000001"))
      assertNull(t, tx("Rs 100 debited from A/c X1111 $t").upiRef)
    val p = tx("Rs 100 debited from A/c X1111 to VPA 9000000001@testbank (UPI Ref ID 700000000001)")
    assertEquals("700000000001", p.upiRef)
    assertNull(p.merchantOrPerson)
  }

  @Test fun `M5 mandate and order refs are not payment refs`() {
    for (r in listOf("mandate ref no 5551234567890", "UMN ref 5551234567890", "order reference number 5551234567890", "Complaint ref no 5551234567890"))
      assertNull(r, tx("Rs 499 debited from A/C X1111 for FAKEFLIX, $r on 21Dec26").upiRef)
    assertEquals("700000000001", tx("Rs 499 debited from A/C X1111, mandate ref no 5551234567890, UPI Ref No 700000000001").upiRef)
  }

  @Test fun `M7 every bank ref wording is read`() {
    for (w in listOf(
      "UTR No. 700000000001", "UTR number: 700000000001", "UTR: 700000000001", "UTR is 700000000001", "RRN No 700000000001", "RRN:700000000001",
      "UPI txn no 700000000001", "UPI txn id: 700000000001", "UPI transaction ID 700000000001", "Refno 700000000001", "Ref No 700000000001",
      "Ref. No. 700000000001", "Ref:700000000001", "UPI Ref ID 700000000001", "UPI Ref No: 700000000001", "UPI Ref 700000000001",
      "IMPS Ref no 700000000001", "UPI:700000000001", "UPI/P2M/700000000001/FAKE", "Reference number 700000000001", "UPI-700000000001-FAKE TEA",
    )) {
      val p = tx("Rs 45 debited from A/C X1111. $w")
      assertEquals(w, "700000000001", p.upiRef)
      assertEquals(w, "UTR", p.refKind)
    }
  }

  @Test fun `NEFT and RTGS refs with letters are read, an IFSC is not`() {
    assertEquals("FAKEH26355123456", tx("Rs 50,000.00 debited from A/C X1111 by NEFT UTR FAKEH26355123456 to TEST PERSON").upiRef)
    assertEquals("FAKEN52026120112345", tx("A/C X1111 credited with Rs 50,000.00. Info NEFT-FAKEN52026120112345-FAKE EMPLOYER").upiRef)
    assertEquals("FAKER52026120112345678", tx("Rs 5,00,000.00 debited from A/C X1111. RTGS UTR No: FAKER52026120112345678").upiRef)
    assertNull(tx("Rs 500.00 debited from A/C X1111 by NEFT to IFSC FAKE0001234").upiRef)
  }

  // ---------------- not a payment (yet) ----------------

  @Test fun `P1 pending and processing payments are not saved`() {
    ignored("pending",
      "Payment of ₹500 to Ravi Test is processing", "Payment of ₹500 to Ravi Test is pending. We will update you soon",
      "Payment of ₹500 to Ravi Test initiated", src = app)
    expect("Payment of ₹500 to Ravi Test was successful", TxType.DEBIT, "500", app)
    // debited for sure, only the other side is pending
    expect("Rs 500 debited from A/C X1111. Credit to Ravi Test is under process", TxType.DEBIT, "500")
    // says both: he decides
    review("Payment processing. You sent ₹500 to Ravi Test", src = app)
  }

  @Test fun `a refund that is only promised is not money received`() {
    ignored("pending", "Refund of Rs 45 has been initiated by Fake Store", "Your refund of Rs 45 will be credited in 5 days", "Refund of Rs 45 from Fake Store is on its way")
    ignored("future", "Rs 45 will be refunded to your card XX1111")
    review("Refund of Rs 45 processed for order 1234567 from Fake Store")
    assertEquals("Fake Store", expect("You have received a refund of Rs 45 from Fake Store in A/C X1111", TxType.REFUND, "45", role = Roles.REFUND).merchantOrPerson)
    expect("₹45 refund from Fake Store", TxType.REFUND, "45", app, Roles.REFUND)
  }

  @Test fun `P7 a failed payment that mentions a refund is failed`() {
    ignored("failed",
      "Payment of ₹500 to Ravi Test failed. If money was debited, refund will be credited in 3-5 days",
      "Payment of ₹500 failed. Refund will be processed in 3 days",
      "Your payment of Rs 500 failed. Rs 500 debited from your account will be refunded in 3-5 days", src = app)
    review("Rs 200 debited from A/C X1111 as charges for cheque return due to insufficient balance")
  }

  @Test fun `P11 auto debit - coming up is ignored, done is saved`() {
    ignored("future",
      "Rs 149.00 will be auto debited from your A/C X1111 on 24Dec26 for FAKEMUSIC",
      "Rs 149.00 will be automatically debited from your A/C X1111 on 24Dec26",
      "Rs 149 will automatically be debited from A/C X1111 on 26Dec26",
      "Rs 149 is due to be auto-debited on 24Dec26 from A/C X1111")
    ignored("mandate", "AutoPay set up successfully for Fakeflix. ₹149 will be debited every month", src = app)
    ignored("mandate", "UPI mandate created for Rs 149 towards FAKEMUSIC from A/C X1111 starting 24Dec26")
    assertEquals("FAKEMUSIC", expect("Rs 149 auto debited from A/C X1111 on 24Dec26 for FAKEMUSIC", TxType.DEBIT, "149").merchantOrPerson)
    assertEquals("Fakeflix", expect("AutoPay successful: Rs 149 for Fakeflix", TxType.DEBIT, "149", app).merchantOrPerson)
    expect("Rs 149 debited from A/C X1111 for FAKEMUSIC. Next debit scheduled on 24Jan27", TxType.DEBIT, "149")
  }

  @Test fun `P12 reminders, codes, requests and referral adverts are not payments`() {
    ignored("future",
      "Your electricity bill of Rs 1,240.00 is due on 05-Jan-27. Please ignore if already paid.",
      "Your payment of Rs 149 to FAKEMUSIC is due. Last paid Rs 139 on 24Nov26")
    ignored("otp", "456789 is the OTP for transaction of Rs 500.00 at FAKE SHOP, sent to your registered mobile", "Your OTP for txn of Rs 500 is 123456")
    ignored("request",
      "₹200 request sent to Ravi Test", "Ravi Test sent you a request for ₹200", "Money requested ₹200 by Ravi Test",
      "Payment request received from Ravi Test for ₹200", "Ravi Test requests ₹200 from you. Pay now", src = app)
    ignored("promo", "Get ₹100 when a friend you invited has paid with PhonePe", "Add ₹500 to UPI Lite and pay faster", src = app)
    // a real debit that also warns about OTPs
    expect("Rs 45.00 debited from A/c X1111. Do not share OTP for any reason", TxType.DEBIT, "45")
  }

  @Test fun `P13 blocked transactions and card limits are not payments`() {
    ignored("blocked", "Suspicious transaction of Rs 5,000.00 blocked on your card XX1111 -ICICI Bank", "Rs 15,000 blocked in your A/C X1111 for IPO application")
    ignored("limit", "Your SBI Debit Card XX1111 daily limit is Rs 50,000.00", "UPI limit has been changed to Rs 10,000 for A/C X1111")
    review("Alert: suspicious transaction of Rs 5000 on your card XX1111. Reply YES to confirm")
    expect("Txn of Rs.649.00 on HDFC Bank Card 1111 at FAKE SHOP on 21-12-26. Avl limit Rs 9,000", TxType.DEBIT, "649")
  }

  // ---------------- real payments that were lost ----------------

  @Test fun `P3 help text and an approved collect request don't hide a debit`() {
    val p = expect("Collect request of Rs 200.00 from Test Store approved. A/C X1111 debited by 200.00 Refno 700000000088 -SBI", TxType.DEBIT, "200")
    assertEquals("Test Store", p.merchantOrPerson)
    assertEquals("Tea Stall", expect("Rs 45.00 debited from A/C X1111 and credited to Tea Stall. If txn failed call 1800000000", TxType.DEBIT, "45").merchantOrPerson)
    expect("A/C X1111 debited Rs 500 to Ravi Test. Your UPI payment request is successful", TxType.DEBIT, "500")
  }

  @Test fun `P4 success wordings are read and never filtered out`() {
    assertEquals("Fake Tea", expect("Transaction successful. ₹45 to Fake Tea", TxType.DEBIT, "45", app).merchantOrPerson)
    assertEquals("Fake Foods", expect("Your payment to Fake Foods of ₹250 was successful. You won a coupon", TxType.DEBIT, "250", app).merchantOrPerson)
    expect("Your ₹45 payment to Fake Tea is complete", TxType.DEBIT, "45", app)
    for (t in listOf("Transaction successful. Rs 45 to Fake Tea", "AutoPay successful: Rs 149", "₹45 debited for Fake Tea", "Refund of ₹45", "You paid ₹45", "Payments: ₹45", "Top-up done ₹500"))
      assertTrue(t, NotifFilter.isPaymentLike(t))
    for (t in listOf("Flat ₹100 off on your next order", "Play and get ₹50 today", "Apply for a credit card, ₹500 joining gift"))
      assertFalse(t, NotifFilter.isPaymentLike(t))
  }

  @Test fun `P4 WhatsApp payment lines pass, chats don't`() {
    for (t in listOf("Sent ₹100 to Ravi Test", "Sent Rs 100 to Ravi Test", "Payment of ₹100 to Ravi Test was successful", "Payment of Rs 100 to Ravi Test was successful", "You sent ₹100 to Ravi Test", "Ravi Test sent you ₹300")) {
      assertTrue(t, NotifFilter.isWhatsAppPayment("WhatsApp", t, false))
      assertTrue(t, read(t, app) is ParseResult.Tx)
      assertFalse(t, NotifFilter.isWhatsAppPayment("WhatsApp", t, true))
    }
    for (t in listOf("bro send me ₹500 for dinner", "I sent ₹100 to mom yesterday", "payment kab karega? ₹500 baki hai"))
      assertFalse(t, NotifFilter.isWhatsAppPayment("Ravi Test", t, false))
  }

  @Test fun `money messages that can't be read go to review, not away`() {
    review(
      "Dear UPI user A/C X1111 debited by 4500000 on date 21Dec26 trf to Test Motors Refno 700000000001",
      "Your A/C X1111 has been debited. Call bank for details",
      "USD 12.00 spent on ICICI Bank Card XX1111 on 21-Dec-26 at FAKE CLOUD",
      "Rs 5,000 credited to Ravi Test")
    review("Payment to Ravi Test successful", "₹500 paid by Ravi Test", "Payment of ₹500 from Ravi Test was successful", src = app)
    expect("Rs.45.00 Dr. from A/C XXXXXX1111 and Cr. to faketea@testbank. Ref:700000000001. AvlBal:Rs5,000.00", TxType.DEBIT, "45")
    ignored("balance", "Dear Customer, the available balance in your A/C X1111 is Rs 12,450.00 as on 21Dec26 -SBI")
  }

  // ---------------- amount ----------------

  @Test fun `P5 a number before Rs is not the amount`() {
    expect("ICICI Bank Acct XX111 Rs 500.00 debited on 21-Dec-26. UPI:700000000039", TxType.DEBIT, "500")
    expect("Your A/C X1111 INR 500.00 debited on 21Dec26", TxType.DEBIT, "500")
    expect("On 21-Dec-26 Rs 500.00 debited from Acct XX111", TxType.DEBIT, "500")
    expect("45 Rs paid to Fake Tea", TxType.DEBIT, "45", app)
    expect("Rs 500/- debited from A/C X1111", TxType.DEBIT, "500")
  }

  @Test fun `P6 cashback, lakh and several amounts`() {
    expect("You got ₹10 cashback on your payment of ₹500 to Test Store", TxType.CREDIT, "10", app, Roles.CASHBACK)
    expect("You paid ₹500 to Test Store and got ₹10 cashback", TxType.DEBIT, "500", app)
    expect("₹10 cashback for you! You paid ₹500 to Test Store", TxType.DEBIT, "500", app)
    review("₹1.5 lakh sent to Ravi Test", "You paid ₹2 crore to Ravi Test", "You paid ₹5k to Ravi Test", "Bill items ₹500 and ₹700. Payment successful to Fake Shop", src = app)
    expect("Your bill of Rs 600 paid. Rs 550.00 debited from A/C X1111 after discount", TxType.DEBIT, "550")
    expect("Rs 118 debited from A/c X1111: charges Rs 100 and GST Rs 18", TxType.DEBIT, "118")
    expect("Available balance in A/c X1111 is Rs 12,450.00. Rs 45 debited on 21Dec26", TxType.DEBIT, "45")
    for (a in listOf("45", "45.00", "45.0")) expect("You paid ₹$a to Fake Tea", TxType.DEBIT, "45", app)
    expect("Rs 1,00,000 debited from A/C X1111", TxType.DEBIT, "100000")
    review("Rs 1.525 debited from A/C X1111") // not a real amount: never shortened to a guess
  }

  // ---------------- direction ----------------

  @Test fun `P2 money that reached a beneficiary is not income`() {
    val p = expect("Dear Customer, Rs 5,000.00 has been credited to beneficiary Ravi Test. IMPS Ref No 700000000077", TxType.DEBIT, "5000")
    assertEquals("700000000077", p.upiRef)
    assertEquals("Ravi Test", p.merchantOrPerson)
    assertNull(tx("Rs 500 credited to beneficiary A/c XX2222. IMPS Ref 700000000001").accountLast4)
    assertEquals("1111", tx("Rs 500 credited to Ravi Test A/c XX2222 from your A/c XX1111. IMPS Ref 700000000001").accountLast4)
    // no ref: can't be tied to the bank's first message
    review("Dear Customer, your NEFT of Rs 10,000.00 has been credited to the beneficiary account on 21Dec26 -SBI")
  }

  @Test fun `P2 sent, then credited to their account, is money out`() {
    for (t in listOf(
      "₹45 sent to Fake Tea. Credited to their bank account", "Rs 45 sent to Ravi Test. Credited to their bank account",
      "Paid ₹45 to Ravi Test. Credited to his bank account", "You paid ₹45 to Ravi Test. Money has been deposited in her HDFC Bank account XX2222",
      "₹45 sent to Ravi Test! Credited to Ravi's bank account", "₹45 sent to Ravi Test. Credited to the other person’s a/c XX2222",
      "₹45 sent to Ravi Test. Received in their account", "₹45 sent to Ravi Test. Their a/c XX2222 credited",
      "₹45 sent to Ravi Test\nCredited to their bank account", "You sent ₹45 to Ravi Test. Credited to bank account XX2222",
      "₹45 sent to Ravi Test. Credited to the receiver's bank account", "₹45 transferred to their bank account",
    )) {
      val p = expect(t, TxType.DEBIT, "45", app)
      assertNull("their account is not mine: $t", p.accountLast4)
    }
    assertEquals("Ravi Test", tx("₹45 sent to Ravi Test. Credited to their bank account", app).merchantOrPerson)
    assertEquals("1111", tx("Rs 45 sent to Ravi Test from A/c XX1111. Credited to their bank account XX2222").accountLast4)
  }

  @Test fun `P2 real credits stay credits`() {
    for (t in listOf(
      "Rs 45 credited to your account", "Ravi Test sent you Rs 45", "Rs 45 sent to you", "Rs 45 credited to a/c XX1111 on 21Dec26 sent by Ravi Test",
      "Rs 45 credited to a/c XX1111 sent by Ravi Test", "Ravi Test sent you ₹45. Credited to your bank account", "₹45 sent to you. Credited to a/c XX1111",
      "Ravi Test paid you ₹45. Credited to bank account XX1111", "₹45 received from Ravi Test. Credited to your bank account",
      "Your A/c XX1111 is credited with Rs 45 sent by Ravi Test", "A/c XX1111 credited Rs 45 from Ravi Test",
      "Rs 45 credited to your Women's Savings A/c XX1111", "Rs 45 credited to Kotak's 811 A/c XX1111", "Rs 45 sent to Atharva Test is credited to your A/c XX1111",
    )) for (src in listOf(sms, app)) {
      val p = expect(t, TxType.CREDIT, "45", src)
      if ("XX1111" in t) assertEquals(t, "1111", p.accountLast4)
    }
  }

  @Test fun `P2 when it can be either way he is asked`() {
    review(
      "₹45 sent to Ravi Test. Credited to a/c XX1111", "₹45 sent to Ravi Test. A/c XX1111 credited", "Paid ₹45 to Ravi Test. Credited to bank account",
      "You sent ₹45 to Ravi Test. Credited to your account", "₹45 credited to their bank account", "Ravi Test has received ₹45 in their account", src = app)
    // the account in such a message may be the other person's, so it must not speak against the bank's own SMS
    assertNull(TxParser.accountIn("₹45 sent to Ravi Test. Credited to a/c XX2222"))
    assertNull(TxParser.accountIn("₹45 sent to Ravi Test. Credited to their a/c XX2222"))
    assertEquals("1111", TxParser.accountIn("INR 45 adjusted in A/c XX1111"))
  }

  @Test fun `card bill is not income and not spending`() {
    expect("Payment of Rs 4,560 received towards your ICICI Bank Credit Card XX1111 on 21-Dec-26", TxType.CREDIT, "4560", role = Roles.SELF_TRANSFER)
    expect("Rs 4,560.00 debited from A/C X1111 for credit card bill payment on 21Dec26", TxType.DEBIT, "4560", role = Roles.SELF_TRANSFER)
  }

  @Test fun `P8 the word refund doesn't turn a debit into a refund`() {
    expect("You paid ₹250 to Metro Mart. Refund policy: see app", TxType.DEBIT, "250", app)
    expect("Rs 45 debited from A/C X1111. Refund, if any, takes 5 days", TxType.DEBIT, "45")
    expect("Rs 300.00 reversed to your A/C X1111 for failed UPI txn Ref 700000000040", TxType.REFUND, "300", role = Roles.REFUND)
    review("Credit of Rs 500 in A/C X1111 has been reversed")
  }

  @Test fun `P9 a shop receipt is not income`() {
    review(
      "Thank you! We have received your payment of Rs 450.00 for order 1187 -TestEats",
      "Payment of Rs 450 received for your order 1187", "Thank you for your payment of Rs 450 at FAKE STORE", "Fake Tea received ₹45 from you")
    expect("We have received Rs 30,000 by NEFT in your A/C X1111", TxType.CREDIT, "30000")
    expect("Payment received. ₹500 from Ravi Test", TxType.CREDIT, "500", app)
  }

  @Test fun `P10 UPI Lite top up is a self transfer, a UPI Lite payment is spending`() {
    for (t in listOf("₹500 added to your UPI Lite account", "UPI Lite balance loaded with ₹500", "UPI Lite top-up of ₹500 successful"))
      expect(t, TxType.DEBIT, "500", app, Roles.SELF_TRANSFER)
    expect("A/C X1111 debited by Rs 500 for UPI Lite top up on 21Dec26. Refno 700000000001", TxType.DEBIT, "500", role = Roles.SELF_TRANSFER)
    expect("Rs 120 credited to your A/c X1111 as UPI Lite account closed", TxType.CREDIT, "120", role = Roles.SELF_TRANSFER)
    expect("You paid ₹20 to Tea Stall using UPI Lite", TxType.DEBIT, "20", app)
  }

  @Test fun `money sent to my account is income, money I sent is not`() {
    expect("Ravi Test has sent Rs 500 to your SBI A/C X1111", TxType.CREDIT, "500")
    expect("You sent Rs 500 to your A/C X2222", TxType.DEBIT, "500", app)
  }

  // ---------------- fake credit, unknown senders ----------------

  @Test fun `P14 unknown senders are flagged and bait goes to review`() {
    review("Congratulations! Rs 2,500 credited to your account. Claim now bit.test/abc", "Rs 2,500 credited to your A/C XX111. Visit http://bit.test/a", from = "JD-WINBIG")
    val plain = "Rs 2,500 credited to your A/C XX111 on 21Dec26"
    assertTrue(tx(plain, from = "JD-WINBIG").unknownSender)
    for (s in listOf("VM-SBIUPI", "AD-ICICIB", "JD-HDFCBK-S", "VK-PHONPE", "AX-ATMSBI")) assertFalse(s, tx(plain, from = s).unknownSender)
    for (s in listOf(null, "", "JD-WINSBI", "57575", "JM-CREDIT")) assertFalse("$s", Banks.isKnownSender(s))
    assertFalse("app alerts have no SMS sender", tx("Ravi Test paid you ₹300", app, "com.phonepe.app").unknownSender)
  }

  // ---------------- date ----------------

  @Test fun `P15 the date printed in the message is read`() {
    val jan1 = day(2027, 1, 1, 0, 4)
    val p = tx("A/C X1111 debited by 45.00 on date 31Dec26 trf to Fake Tea Refno 700000000001", at = jan1)
    assertEquals(day(2026, 12, 31), p.msgDate)
    assertEquals("the received time is kept", jan1, p.time)
    for (d in listOf("21Dec26", "21-Dec-26", "21-DEC-2026", "21-12-26", "21/12/26", "21-12-2026", "2026-12-21", "21 Dec 2026", "21 Dec", "2026-12-21:21:10:05"))
      assertEquals(d, day(2026, 12, 21), tx("Rs 45 debited from A/C X1111 on $d at FAKE TEA").msgDate)
    assertEquals("no year, over new year", day(2026, 12, 31), tx("Rs 45 debited from A/C X1111 on 31 Dec", at = jan1).msgDate)
  }

  @Test fun `P15 other dates are not the payment date`() {
    for (t in listOf("", " on 21-12-25", " on 45-12-26", " on 24Jan27", ". Next due on 25Dec26", " for bill due 20Dec26"))
      assertNull(t, tx("Rs 45 debited from A/C X1111$t").msgDate)
    assertEquals(day(2026, 12, 23), tx("Bill dated 01-12-26 of Rs 500 paid on 23/12/2026 from A/C X1111").msgDate)
  }

  // ---------------- names ----------------

  @Test fun `P16 names are whole and clean`() {
    for (n in listOf("K. Patil", "Dr. Test Sharma", "99 Pancakes", "Cafe On Wheels", "Ravi Test", "FAKE TEA CO"))
      for (end in listOf("", ". Tap to see details", " on 21 Dec", " via UPI", ". UPI Ref 700000000001"))
        assertEquals("$n$end", n, tx("You paid ₹200 to $n$end", app).merchantOrPerson)
    assertEquals("Ravi Test", tx("Payment of ₹500 to Ravi Test was successful", app).merchantOrPerson)
    assertEquals("Ravi Test", tx("Google Pay. Ravi Test paid you ₹300", app).merchantOrPerson)
    assertEquals("Ravi Test", tx("Payment received. Ravi Test paid you ₹300", app).merchantOrPerson)
    assertEquals("K. Patil", tx("K. Patil has sent you ₹300", app).merchantOrPerson)
  }

  @Test fun `title and body are joined without the app name`() {
    assertEquals("Ravi Test paid you ₹300", NotifFilter.combine("Google Pay", "Ravi Test paid you ₹300"))
    assertEquals("Paid ₹45 to Fake Tea", NotifFilter.combine(" PhonePe ", " Paid ₹45 to Fake Tea "))
    assertEquals("You sent ₹45", NotifFilter.combine("WhatsApp", "You sent ₹45"))
    assertEquals("Payment successful. ₹45 to Fake Tea", NotifFilter.combine("Payment successful", "₹45 to Fake Tea"))
    assertEquals("Payment successful! ₹45 to Fake Tea", NotifFilter.combine("Payment successful!", "₹45 to Fake Tea"))
    assertEquals("Ravi Test sent you ₹300", NotifFilter.combine("Ravi Test", "Ravi Test sent you ₹300"))
    assertEquals("Google Pay", NotifFilter.combine("Google Pay", null))
    assertEquals("₹45 paid", NotifFilter.combine(null, "₹45 paid"))
    assertEquals("Ravi Test", tx(NotifFilter.combine("Ravi Test", "Paid you ₹500"), app).merchantOrPerson)
  }

  @Test fun `D7 only my whole name is me`() {
    val own = listOf("Priya Nair", "Test M User")
    for (w in listOf("PRIYA NAIR", "Mrs PRIYA NAIR", "NAIR PRIYA", "PRIYANAIR", "PRIYA K NAIR", "TEST USER", "Test M. User", "priyanair@testbank"))
      assertTrue(w, OwnNames.matches(w, own))
    for (w in listOf("NAIR", "PRIYA", "PRIYA N", "PRIYA NAIR STORES", "ANITA NAIR", "TEST K USER", "priya@testbank", "USER", "", null))
      assertFalse("$w", OwnNames.matches(w, own))
    assertFalse(OwnNames.matches("RAMESH", listOf("RAM")))
    assertTrue(OwnNames.matches("Ram", listOf("RAM")))
  }

  @Test fun `no message makes the parser crash or hang`() {
    val parts = listOf("Rs", "₹", "45.00", "1,00,000", "debited", "credited", "A/C X1111", "to", "from", ".", ";", "refund", "if", "UPI", "Ref", "700000000001", "21Dec26", "cashback", "will be", "failed", "@", "payment", "successful")
    val r = java.util.Random(7)
    repeat(4000) {
      val t = (0..r.nextInt(40)).joinToString(" ") { parts[r.nextInt(parts.size)] }
      try {
        read(t, if (r.nextBoolean()) sms else app)
      } catch (e: Throwable) {
        fail("$e <- $t")
      }
    }
    read("payment ".repeat(3000))
    read("Rs 45 debited to " + "abc ".repeat(3000))
    read("Rs 45 debited if " + "abc ".repeat(20000))
    read("Rs 45 " + "1".repeat(20000))
  }
}

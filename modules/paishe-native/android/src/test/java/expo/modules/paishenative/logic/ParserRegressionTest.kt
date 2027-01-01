package expo.modules.paishenative.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** Ordinary wordings that the stricter parser dropped, misread or sent to review. Every message, name and number is invented. */
class ParserRegressionTest {
  private val now = Calendar.getInstance().apply { clear(); set(2026, 11, 24, 10, 0) }.timeInMillis

  private fun sms(t: String) = TxParser.classify(t, "VM-SBIUPI", Sources.SMS, now)
  private fun app(t: String) = TxParser.classify(t, "com.phonepe.app", Sources.NOTIFICATION, now)
  private fun pay(t: String, r: ParseResult, type: TxType, paise: Long, who: String? = null): ParsedTx {
    assertTrue("$t -> $r", r is ParseResult.Tx)
    val p = (r as ParseResult.Tx).tx
    assertEquals(t, type, p.type)
    assertEquals(t, paise, p.amountPaise)
    if (who != null) assertEquals(t, who, p.merchantOrPerson)
    return p
  }

  @Test fun `card purchases without the word spent`() {
    for (t in listOf(
      "Thank you for using SBI Debit Card XX1111 for a purchase worth Rs 499.00 on POS 123456 at FAKE MART on 21Dec26",
      "Dear Customer, thank you for using your SBI Debit Card ending 1111 for Rs.499.00 at FAKE MART on 21Dec26. Ref No 1234",
      "Txn Rs 499.00 on Debit card XX1111 at FAKE MART on 21-12-26. Not you? Call 1800",
    )) assertEquals(t, "1111", pay(t, sms(t), TxType.DEBIT, 49900, "FAKE MART").accountLast4)
  }

  @Test fun `EMI paid from my account`() {
    val t = "EMI of Rs 2,500.00 for Loan XX2222 is paid from A/c XX1111. Thank you"
    pay(t, sms(t), TxType.DEBIT, 250000)
  }

  @Test fun `a dot inside a name doesn't end the sentence`() {
    for (n in listOf("K. PATIL", "Dr. Fake", "FAKE PVT. LTD")) {
      val t = "Payment of ₹45 to $n was successful"
      pay(t, app(t), TxType.DEBIT, 4500, n)
      assertEquals(ParseResult.Ignored("pending"), app("Payment of ₹45 to $n is pending"))
      assertEquals(ParseResult.Ignored("failed"), app("Payment of ₹45 to $n failed. Try again"))
    }
  }

  @Test fun `a name that ends in a dot`() {
    val t = "Payment of ₹45 to FAKE PVT. LTD. was successful"
    pay(t, app(t), TxType.DEBIT, 4500, "FAKE PVT. LTD")
  }

  @Test fun `words inside a shop name don't hide the payment`() {
    for (n in listOf("PENDING SINGH", "Blocked Shoes", "INITIATED ART", "PAYMENT PROCESSING CO", "FAILED ART", "IF CAFE", "When In Rome", "THIS MONTH STORE", "GET FIT", "BE HAPPY")) {
      for (t in listOf("You paid ₹45 to $n", "Payment of ₹45 to $n was successful", "₹45 sent to $n. UPI transaction ID 700000000001")) pay(t, app(t), TxType.DEBIT, 4500, n)
      for (t in listOf("Txn of Rs.45.00 on SBI Debit Card 1111 at $n on 21-12-26. Avl bal Rs 9,000", "Rs 45 sent to $n from A/c X1111 on 21-12-26. Ref 700000000001")) pay(t, sms(t), TxType.DEBIT, 4500)
      assertEquals(ParseResult.Ignored("pending"), app("Payment of ₹45 to $n is pending"))
      assertEquals(ParseResult.Ignored("failed"), app("Payment of ₹45 to $n failed"))
    }
    assertEquals(ParseResult.Ignored("failed"), app("₹45 to Ravi Test Failed Tap To Retry"))
    assertEquals(ParseResult.Unrecognized, app("Payment of ₹45 to Ravi Test Pending Tap To View"))
  }

  @Test fun `how long it takes doesn't make a sent payment unclear`() {
    for (t in listOf("You sent ₹500 to Ravi Test. Usually arrives in 2 min", "₹500 paid to Ravi Test. Money will be credited within 2 hours"))
      pay(t, app(t), TxType.DEBIT, 50000, "Ravi Test")
    assertEquals(ParseResult.Ignored("pending"), app("Your refund of ₹45 will be credited in 5 days"))
  }

  @Test fun `money messages are not dropped silently`() {
    assertEquals(ParseResult.Unrecognized, sms("NEFT of Rs 800 initiated from A/c X1111 to Ravi Test. UTR FAKEH26355123456"))
    assertEquals(ParseResult.Unrecognized, app("Your request for ₹200 was paid by Ravi Test"))
    assertEquals(ParseResult.Unrecognized, sms("When you used your card XX1111, Rs 45 was debited at FAKE TEA. Avl Bal Rs 500"))
    // but help text and adverts still stay out of the review list
    assertEquals(ParseResult.Ignored("balance"), sms("Your available balance is Rs 500. If debited wrongly call 1800"))
    assertEquals(ParseResult.Ignored("promo"), sms("Loan offer: purchase of Rs 50000 on card at 0% EMI. Apply now"))
    // my own payment, confirmed by the shop: never income
    assertEquals(ParseResult.Unrecognized, app("Your payment of ₹45 to Fake Tea was received"))
    val t = "ATM withdrawal of Rs 2000 from A/c X1111 on 21Dec26. Daily limit Rs 20000"
    assertEquals(Roles.CASH, pay(t, sms(t), TxType.DEBIT, 200000).suggestedRole)
  }

  @Test fun `direction and account when two accounts are named`() {
    val a = "Rs.5,000.00 transferred to A/c XX2222 from your A/c XX1111 on 21-12-26. Ref 700000000001"
    assertEquals("1111", pay(a, sms(a), TxType.DEBIT, 500000).accountLast4)
    val b = "Rs 500 transferred to your A/c XX1111 from A/c XX2222 of Ravi Test"
    assertEquals("1111", pay(b, sms(b), TxType.CREDIT, 50000).accountLast4)
    val c = "Rs 500 sent to YOUR STORE from A/c X1111 on 21-12-26. Ref 700000000001"
    pay(c, sms(c), TxType.DEBIT, 50000)
    val d = "Your NEFT UTR FAKEH26355123456 of Rs 5000 debited from A/c XX1111 on 21Dec26 credited to beneficiary Ravi Test A/c XX2222"
    assertEquals("1111", pay(d, sms(d), TxType.DEBIT, 500000).accountLast4)
    val e = "Your A/c XX1111 is debited Rs 500; credited to beneficiary Ravi Test A/c XX2222. Ref 700000000001"
    assertEquals("1111", pay(e, sms(e), TxType.DEBIT, 50000).accountLast4)
    val f = "ICICI Bank Acc XX111 debited Rs. 120.00 on 21-Dec-26 InfoACH*FAKE*1234.Avl Bal Rs. 3,000.00.To dispute call 18002662"
    val p = pay(f, sms(f), TxType.DEBIT, 12000)
    assertEquals("111", p.accountLast4)
    assertNull(p.merchantOrPerson)
  }

  @Test fun `names stop at the right word`() {
    val atm = "Rs.1000 withdrawn at SBI ATM S1BW000111 from A/cX1111 on 21Dec26. Available Balance Rs.5000"
    assertEquals(Roles.CASH, pay(atm, sms(atm), TxType.DEBIT, 100000, "ATM cash").suggestedRole)
    val a = "Rs 500.00 debited from ICICI Bank Savings Account XX111 on 21-Dec-26 towards FAKEFLIX for UPI Mandate AutoPay Retrieval Ref No.700000000001"
    pay(a, sms(a), TxType.DEBIT, 50000, "FAKEFLIX")
    val b = "Rs 300.00 refund from FAKEZON credited to your Credit Card XX1111"
    pay(b, sms(b), TxType.REFUND, 30000, "FAKEZON")
    val c = "AutoPay of ₹149 for Fakeflix executed successfully"
    pay(c, app(c), TxType.DEBIT, 14900, "Fakeflix")
  }
}

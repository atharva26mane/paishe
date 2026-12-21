package expo.modules.paishenative.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Realistic sample messages. All names are masked (XXXX) and all account / ref numbers are fake.
 * SBI and ICICI are tested most (the user's banks), modelled on his real message formats.
 */
class TxParserTest {

  private data class Expect(
    val type: TxType? = null,
    val amount: String? = null,
    val merchant: String? = null,
    val acct: String? = null,
    val ref: String? = null,
    val role: String? = null,
    val ignored: Boolean = false,
    val unrecognized: Boolean = false,
    val checkMerchant: Boolean = true,
  )

  private data class Case(val name: String, val text: String, val source: String, val e: Expect)

  private fun sms(name: String, text: String, e: Expect) = Case(name, text, Sources.SMS, e)
  private fun app(name: String, text: String, e: Expect) = Case(name, text, Sources.NOTIFICATION, e)
  private fun debit(amount: String, merchant: String? = null, acct: String? = null, ref: String? = null, role: String? = null, checkMerchant: Boolean = true) =
    Expect(TxType.DEBIT, amount, merchant, acct, ref, role, checkMerchant = checkMerchant)
  private fun credit(amount: String, merchant: String? = null, acct: String? = null, ref: String? = null, role: String? = null, checkMerchant: Boolean = true) =
    Expect(TxType.CREDIT, amount, merchant, acct, ref, role, checkMerchant = checkMerchant)
  private fun refund(amount: String, merchant: String? = null, acct: String? = null, ref: String? = null, checkMerchant: Boolean = true) =
    Expect(TxType.REFUND, amount, merchant, acct, ref, Roles.REFUND, checkMerchant = checkMerchant)
  private val IGNORE = Expect(ignored = true)
  private val UNRECOGNIZED = Expect(unrecognized = true)

  private val cases = listOf(
    // ---------------- SBI (his bank) ----------------
    sms("SBI UPI debit (real format)",
      "Dear UPI user A/C X6337 debited by 45.00 on date 21Dec26 trf to HungerBox Refno 051484319274 If not u? call-1800111109 for other services-18001234-SBI.",
      debit("45.00", "HungerBox", "6337", "051484319274")),
    sms("SBI UPI debit to person",
      "Dear UPI user A/C X6337 debited by 1,200.00 on date 19Dec26 trf to XXXX XXXX Refno 051484319280 If not u? call-1800111109 for other services-18001234-SBI.",
      debit("1200.00", "XXXX XXXX", "6337", "051484319280")),
    sms("SBI UPI debit whole rupees",
      "Dear UPI user A/C X6337 debited by 60 on date 20Dec26 trf to XXXX Tea Stall Refno 051484319281 If not u? call-1800111109 for other services-18001234-SBI.",
      debit("60.00", "XXXX Tea Stall", "6337", "051484319281")),
    sms("SBI UPI credit same style",
      "Dear UPI user A/C X6337 credited by 250.00 on date 20Dec26 trf from XXXX XXXX Refno 435612345679 If not u? call-1800111109 for other services-18001234-SBI.",
      credit("250.00", "XXXX XXXX", "6337", "435612345679")),
    sms("SBI UPI credit (Rs, no name)",
      "Dear SBI UPI User, ur A/cX6337 credited by Rs500 on 21Dec26 by  (Ref no 435612345678)",
      credit("500.00", null, "6337", "435612345678")),
    sms("SBI ATM withdrawal",
      "Dear Customer, Rs.2000 withdrawn at ATM SBI0012345 from A/cX6337 on 21Dec26 Transaction Number 1234. Avl Bal Rs.10450.50. If not done by you, call 1800111109 -SBI",
      debit("2000.00", "ATM cash", "6337", null, Roles.CASH)),
    sms("SBI NEFT salary credit",
      "Dear Customer, Your A/C XXXXX6337 has a credit by NEFT of Rs 30,000.00 on 01/12/26 by ACME TECHNOLOGIES PVT LTD. Avl Bal Rs 45,210.75 -SBI",
      credit("30000.00", "ACME TECHNOLOGIES PVT LTD", "6337")),
    sms("SBI debit by transfer",
      "Dear Customer, Your A/C XXXXX6337 has a debit by transfer of Rs 1,250.00 on 15Dec26. Avl Bal Rs 12,000.00 -SBI",
      debit("1250.00", null, "6337")),
    sms("SBI refund of failed txn",
      "Dear UPI user A/C X6337 credited by 45.00 on date 21Dec26 as refund of failed txn Refno 051484319274 -SBI",
      refund("45.00", null, "6337", "051484319274", checkMerchant = false)),
    sms("SBI reversal",
      "Dear Customer, Rs.300.00 reversed to your A/C X6337 on 20Dec26 for failed UPI txn Ref 493299602040 -SBI",
      refund("300.00", null, "6337", "493299602040", checkMerchant = false)),
    sms("SBI OTP", "OTP for online purchase of Rs. 1,499.00 at AMAZON thru State Bank Debit Card ending 1234 is 456789. Do not share this with anyone.", IGNORE),
    sms("SBI OTP short", "456789 is your OTP for SBI UPI registration. Do not share it with anyone -SBI", IGNORE),
    sms("SBI will be debited", "Dear Customer, Rs 499.00 will be debited from your A/C X6337 on 25Dec26 towards NETFLIX mandate. -SBI", IGNORE),
    sms("SBI will be debited UPI style", "Dear UPI user A/C X6337 will be debited by 149.00 on date 24Dec26 for autopay to SPOTIFY. -SBI", IGNORE),
    sms("SBI failed", "Dear UPI user, your transaction of Rs 45.00 to HungerBox on 21Dec26 has failed. Ref 051484319275. Amount if debited will be credited back -SBI", IGNORE),
    sms("SBI request", "XXXX XXXX has requested Rs.200.00 from you on UPI. Ignore if you don't know the sender -SBI", IGNORE),
    sms("SBI balance only", "Dear Customer, the available balance in your A/C X6337 is Rs 12,450.00 as on 21Dec26 -SBI", IGNORE),
    sms("SBI loan promo", "Get pre-approved personal loan up to Rs 5,00,000 on YONO SBI. Apply now T&C", IGNORE),
    sms("SBI no-currency unknown verb -> unrecognized", "Dear UPI user A/C X6337 adjusted by 45.00 on date 21Dec26 Refno 051484319276 -SBI", UNRECOGNIZED),

    // ---------------- ICICI (his bank) ----------------
    sms("ICICI UPI debit (real format)",
      "ICICI Bank Acct XX497 debited for Rs 500.00 on 20-Dec-26; XXXX XXXX credited. UPI:493299602039. Call 18002662 for dispute. SMS BLOCK 497 to 9215676766.",
      debit("500.00", "XXXX XXXX", "497", "493299602039")),
    sms("ICICI UPI debit merchant",
      "ICICI Bank Acct XX497 debited for Rs 120.00 on 21-Dec-26; Swiggy credited. UPI:493299602041. Call 18002662 for dispute. SMS BLOCK 497 to 9215676766.",
      debit("120.00", "Swiggy", "497", "493299602041")),
    sms("ICICI UPI debit Indian commas",
      "ICICI Bank Acct XX497 debited for Rs 1,00,000.00 on 21-Dec-26; XXXX XXXX credited. UPI:493299602050. Call 18002662 for dispute. SMS BLOCK 497 to 9215676766.",
      debit("100000.00", "XXXX XXXX", "497", "493299602050")),
    sms("ICICI UPI credit",
      "Dear Customer, Acct XX497 is credited with Rs 750.00 on 20-Dec-26 from XXXX XXXX. UPI:493299602042-ICICI Bank.",
      credit("750.00", "XXXX XXXX", "497", "493299602042")),
    sms("ICICI card spend",
      "INR 1,299.00 spent using ICICI Bank Card XX1234 on 19-Dec-26 on AMAZON PAY IN. Avl Limit: INR 48,701.00. If not you, call 1800 2662/SMS BLOCK 1234 to 9215676766",
      debit("1299.00", "AMAZON PAY IN", "1234")),
    sms("ICICI salary NEFT",
      "ICICI Bank Account XX497 credited:Rs. 32,500.00 on 01-Dec-26. Info NEFT-HDFCN52026120112345-ACME TECHNOLOGIES PVT LTD. Available Balance is Rs. 40,210.00.",
      credit("32500.00", "ACME TECHNOLOGIES PVT LTD", "497")),
    sms("ICICI IMPS credit",
      "Dear Customer, your ICICI Bank Account XX497 has been credited with INR 2,000.00 on 21-Dec-26. Info:IMPS/P2A/435699887766/XXXX XXXX. Available Balance is INR 11,210.00.",
      credit("2000.00", "XXXX XXXX", "497", "435699887766")),
    sms("ICICI reversal",
      "Dear Customer, Acct XX497 is credited with Rs 500.00 on 21-Dec-26 as reversal of transaction with UPI:493299602039.-ICICI Bank.",
      refund("500.00", null, "497", "493299602039", checkMerchant = false)),
    sms("ICICI ATM", "ICICI Bank Acct XX497 debited with INR 3,000.00 on 18-Dec-26 at ATM. Avl Bal INR 9,210.00. Call 18002662 if not done by you.",
      debit("3000.00", "ATM cash", "497", null, Roles.CASH)),
    sms("ICICI card bill paid (credit on card)",
      "Dear Customer, Payment of INR 4,560.00 has been received on your ICICI Bank Credit Card Account XX1234 on 02-Jan-27. Thank you.",
      credit("4560.00", null, "1234", checkMerchant = false)),
    sms("ICICI cashback", "Cashback of Rs 50.00 has been credited to your ICICI Bank Acct XX497 on 20-Dec-26.",
      credit("50.00", null, "497", null, Roles.CASHBACK, checkMerchant = false)),
    sms("ICICI OTP", "123456 is the OTP for transaction of INR 500.00 on your ICICI Bank Card XX1234 at AMAZON. OTP valid for 10 mins. Do not share OTP with anyone.", IGNORE),
    sms("ICICI will be debited", "Dear Customer, Rs 199.00 will be debited from ICICI Bank Acct XX497 on 24-Dec-26 towards SPOTIFY mandate. To cancel, visit iMobile.", IGNORE),
    sms("ICICI will be debited (real style)", "ICICI Bank Acct XX497 will be debited for Rs 299.00 on 25-Dec-26 towards JIOHOTSTAR. Call 18002662 for dispute.", IGNORE),
    sms("ICICI card bill due", "ICICI Bank Credit Card XX1234 statement: Total amount due INR 4,560.00, Min amount due INR 230.00. Due date 05-Jan-27.", IGNORE),
    sms("ICICI failed", "Dear Customer, transaction of Rs 250.00 from Acct XX497 to XXXX XXXX on 20-Dec-26 has failed. UPI:493299602043. -ICICI Bank", IGNORE),
    sms("ICICI limit promo", "Your ICICI Bank Credit Card XX1234 limit has been increased to INR 1,00,000. Enjoy more shopping!", IGNORE),
    sms("ICICI request", "XXXX XXXX has requested money of Rs 300.00 from you via UPI. Pay in iMobile.", IGNORE),
    sms("ICICI debit, payee is the credited one (phone not amount)",
      "ICICI Bank Acct XX497 debited for Rs 45.00 on 21-Dec-26; HUNGERBOX credited. UPI:493299602044. Call 18002662 for dispute. SMS BLOCK 497 to 9215676766.",
      debit("45.00", "HUNGERBOX", "497", "493299602044")),

    // ---------------- HDFC ----------------
    sms("HDFC UPI sent",
      "Sent Rs.250.00 From HDFC Bank A/C *1234 To XXXX XXXX On 20/12/26 Ref 435612345680 Not You? Call 18002586161/SMS BLOCK UPI to 7308080808",
      debit("250.00", "XXXX XXXX", "1234", "435612345680")),
    sms("HDFC money received",
      "Money Received - INR 1,000.00 in your HDFC Bank A/c xx1234 on 20-12-26 by A/c linked to VPA xxxx@okaxis (UPI Ref No 435612345681).",
      credit("1000.00", "xxxx@okaxis", "1234", "435612345681")),
    sms("HDFC card spend",
      "Spent Rs.649 On HDFC Bank Card 5678 At ZOMATO On 2026-12-20:21:10:05 Not You? To Block+Reissue Call 18002586161/SMS BLOCK CC 5678 to 7308080808",
      debit("649.00", "ZOMATO", "5678")),
    sms("HDFC salary",
      "Update! INR 35,000.00 deposited in HDFC Bank A/c XX1234 on 01-DEC-26 for NEFT Cr-CITI0000001-ACME CORP-XXXX XXXX-CITIN52026120100001.Avl bal INR 52,340.20. Cheque deposits in A/C are subject to clearing",
      credit("35000.00", null, "1234", checkMerchant = false)),
    sms("HDFC refund", "Refund of Rs.399.00 from MYNTRA has been credited to your HDFC Bank Card XX5678 on 19-12-26.",
      refund("399.00", "MYNTRA", "5678")),
    sms("HDFC autopay future", "Alert: Rs.649.00 will be debited from your HDFC Bank Card 5678 on 23-12-26 for NETFLIX via autopay (E-mandate). Reply 'OPT OUT' to cancel.", IGNORE),
    sms("HDFC OTP", "OTP is 482910 for txn of INR 2,500.00 at FLIPKART on HDFC Bank card ending 5678. Valid till 10:21. Do not share OTP for security reasons", IGNORE),
    sms("HDFC declined", "Txn of Rs.5000.00 on HDFC Bank Card 5678 at CROMA declined due to insufficient balance.", IGNORE),

    // ---------------- Axis ----------------
    sms("Axis UPI debit",
      "INR 300.00 debited A/c no. XX8899 20-12-26 14:22:11 UPI/P2M/435612345682/RAPIDO Not you? SMS BLOCKUPI Cust ID to 919951860002 Axis Bank",
      debit("300.00", "RAPIDO", "8899", "435612345682")),
    sms("Axis UPI credit",
      "INR 1,500.00 credited A/c no. XX8899 20-12-26 10:05:33 UPI/P2A/435612345683/XXXX XXXX - Axis Bank",
      credit("1500.00", "XXXX XXXX", "8899", "435612345683")),
    sms("Axis card spend",
      "Spent INR 799 Axis Bank Card no. XX4321 19-12-26 18:30:15 IST BOOKMYSHOW Avl Limit: INR 62,201.00 Not you? SMS BLOCK 4321 to 919951860002",
      debit("799.00", null, "4321", checkMerchant = false)),
    sms("Axis POS purchase",
      "INR 1,250.50 debited from A/c XX8899 on 20-12-26 for POS purchase at DMART. Axis Bank",
      debit("1250.50", "DMART", "8899")),

    // ---------------- Kotak ----------------
    sms("Kotak sent", "Sent Rs.150.00 from Kotak Bank AC X5566 to xxxx@ybl on 21-12-26.UPI Ref 435612345684. Not you, https://kotak.com/KBANKT/Fraud",
      debit("150.00", "xxxx@ybl", "5566", "435612345684")),
    sms("Kotak received", "Received Rs.2000.00 in your Kotak Bank AC X5566 from xxxx@okicici on 20-12-26.UPI Ref:435612345685.",
      credit("2000.00", "xxxx@okicici", "5566", "435612345685")),

    // ---------------- PNB ----------------
    sms("PNB debit", "Ac XXXXXXXX7788 debited INR 1,200.00 on 20-12-26 18:12:10 thru UPI:435612345686. Bal INR 8,450.00 CR. Not you? Call 18001802222-PNB",
      debit("1200.00", null, "7788", "435612345686", checkMerchant = false)),
    sms("PNB credit", "Ac XXXXXXXX7788 credited INR 5,000.00 on 21-12-26 10:01:02 thru NEFT. Bal INR 13,450.00 CR -PNB",
      credit("5000.00", null, "7788", checkMerchant = false)),

    // ---------------- Bank of Baroda ----------------
    sms("BoB transfer out", "Rs.600.00 transferred from A/c ...3344 to:UPI/435612345687. Total Bal:Rs.4,200.00CR. Avlbl Amt:Rs.4,200.00(21-12-2026 12:10:11) - Bank of Baroda",
      debit("600.00", null, "3344", "435612345687", checkMerchant = false)),
    sms("BoB credit", "Rs.3000.00 Credited to A/c ...3344 thru UPI/435612345688 by XXXX XXXX. Total Bal:Rs.7200.00CR. Avlbl Amt:Rs.7200.00(21-12-2026) - Bank of Baroda",
      credit("3000.00", "XXXX XXXX", "3344", "435612345688")),

    // ---------------- Union Bank ----------------
    sms("Union debit", "A/c *9911 Debited for Rs:250.00 on 20-12-2026 19:10:44 by Mob Bk ref no 435612345689 Avl Bal Rs:1,750.00.If not you, Call 1800222243 -Union Bank of India",
      debit("250.00", null, "9911", "435612345689", checkMerchant = false)),
    sms("Union credit", "A/c *9911 Credited for Rs:1000.00 on 21-12-2026 08:00:12 by Mob Bk ref no 435612345690 Avl Bal Rs:2,750.00 -Union Bank of India",
      credit("1000.00", null, "9911", "435612345690", checkMerchant = false)),

    // ---------------- IDFC FIRST ----------------
    sms("IDFC debit", "Your A/C XXXXXXX2233 has been debited by INR 999.00 on 20/12/2026 towards UPI/435612345691/SWIGGY. Bal: INR 20,001.00. Not you? Call 18002700720 - IDFC FIRST Bank",
      debit("999.00", "SWIGGY", "2233", "435612345691")),
    sms("IDFC NEFT credit", "Your A/C XXXXXXX2233 has been credited with INR 12,000.00 on 21/12/2026 by NEFT from ACME CORP. Bal: INR 32,001.00 - IDFC FIRST Bank",
      credit("12000.00", "ACME CORP", "2233")),

    // ---------------- Federal ----------------
    sms("Federal debit VPA", "Rs 450.00 debited from your A/c XX6677 to VPA swiggy@icici on 20-12-2026 (UPI Ref No 435612345692). Not you? call 18004251199 - Federal Bank",
      debit("450.00", "swiggy@icici", "6677", "435612345692")),
    sms("Federal credit VPA", "Rs 80.00 credited to your A/c XX6677 from VPA xxxx@okaxis on 21-12-2026 (UPI Ref No 435612345693) - Federal Bank",
      credit("80.00", "xxxx@okaxis", "6677", "435612345693")),
    sms("Federal rupee sign lakh", "₹1,00,000 credited to your A/c XX6677 on 01-12-2026 by NEFT from ACME CORP. -Federal Bank",
      credit("100000.00", "ACME CORP", "6677")),

    // ---------------- UPI app notifications ----------------
    app("GPay paid", "Payment successful. Paid ₹45.00 to HungerBox. UPI transaction ID: 435612345694", debit("45.00", "HungerBox", null, "435612345694")),
    app("GPay received", "XXXX XXXX paid you ₹500.00", credit("500.00", "XXXX XXXX")),
    app("GPay cashback", "You won ₹25 cashback!. It's been added to your bank account", credit("25.00", null, null, null, Roles.CASHBACK, checkMerchant = false)),
    app("PhonePe received", "Received ₹250 from XXXX XXXX", credit("250.00", "XXXX XXXX")),
    app("PhonePe paid", "Paid ₹120 to Rapido. Paid from XXXX Bank", debit("120.00", "Rapido")),
    app("PhonePe request", "XXXX XXXX has requested ₹200. Tap to pay", IGNORE),
    app("Paytm paid", "Paid Rs.60 to XXXX Tea Stall from Paytm Balance", debit("60.00", "XXXX Tea Stall")),
    app("WhatsApp Pay sent", "You sent ₹100 to XXXX XXXX", debit("100.00", "XXXX XXXX")),
    app("WhatsApp Pay received", "XXXX XXXX sent you ₹300", credit("300.00", "XXXX XXXX")),
    app("App reminder due", "Reminder: your electricity bill of ₹1,240 is due on 25 Dec", IGNORE),
    app("App payment failed", "Payment of ₹500 to XXXX XXXX failed. Any amount debited will be refunded in 3-5 days", IGNORE),

    // ---------------- other ignore / edge cases ----------------
    sms("Card offer promo", "Congratulations! You are eligible for a credit card with limit up to Rs 2,00,000. Apply now: http://example.invalid", IGNORE),
    sms("Recharge cashback promo", "Flat 20% cashback up to Rs 150 on your next recharge. Use code SAVE20", IGNORE),
    sms("Bill generated", "Your Airtel bill of Rs 499.00 has been generated. Due date 28-12-2026", IGNORE),
    sms("Salary will be credited", "Salary of Rs 30,000 will be credited on 31-12-2026", IGNORE),
    sms("Wallet cashback credited", "Cashback of Rs 15 credited to your Paytm wallet", credit("15.00", null, null, null, Roles.CASHBACK, checkMerchant = false)),
    sms("Unknown money message", "Rs 500 processed for XXXX via your account", UNRECOGNIZED),
    sms("Not money", "Your parcel will arrive today between 2 and 6 PM", Expect()),
  )

  @Test
  fun hasAtLeastSixtyCases() {
    assertTrue("need 60+ cases, have ${cases.size}", cases.size >= 60)
  }

  @Test
  fun allCases() {
    val failures = mutableListOf<String>()
    for (c in cases) {
      val r = TxParser.classify(c.text, "TEST", c.source, 1_000L)
      val e = c.e
      val problem: String? = when {
        e.ignored -> if (r !is ParseResult.Ignored) "expected IGNORED, got $r" else null
        e.unrecognized -> if (r !is ParseResult.Unrecognized) "expected UNRECOGNIZED, got $r" else null
        e.type == null -> if (r !is ParseResult.NotMoney) "expected NOT MONEY, got $r" else null
        r !is ParseResult.Tx -> "expected ${e.type}, got $r"
        else -> {
          val t = r.tx
          val p = mutableListOf<String>()
          if (t.type != e.type) p.add("type ${t.type} != ${e.type}")
          if (t.amountPaise != TxParser.toPaise(e.amount!!)) p.add("amount ${t.amountPaise} != ${e.amount}")
          if (e.checkMerchant && t.merchantOrPerson != e.merchant) p.add("merchant '${t.merchantOrPerson}' != '${e.merchant}'")
          if (e.acct != null && t.accountLast4 != e.acct) p.add("acct ${t.accountLast4} != ${e.acct}")
          if (e.ref != null && t.upiRef != e.ref) p.add("ref ${t.upiRef} != ${e.ref}")
          if (e.role != null && t.suggestedRole != e.role) p.add("role ${t.suggestedRole} != ${e.role}")
          if (p.isEmpty()) null else p.joinToString("; ")
        }
      }
      if (problem != null) failures.add("[${c.name}] $problem")
    }
    if (failures.isNotEmpty()) fail("${failures.size} of ${cases.size} cases failed:\n" + failures.joinToString("\n"))
  }

  @Test
  fun balanceIsNeverTheAmount() {
    val t = TxParser.parse("Dear Customer, Rs.2000 withdrawn at ATM from A/cX6337 on 21Dec26. Avl Bal Rs.10450.50 -SBI", "SBI", Sources.SMS, 0)!!
    assertEquals(200000L, t.amountPaise)
    assertEquals(1045050L, t.balanceAfterPaise)
  }

  @Test
  fun phoneNumbersAreNotAmounts() {
    val t = TxParser.parse("Dear UPI user A/C X6337 debited by 45.00 on date 21Dec26 trf to HungerBox Refno 051484319274 If not u? call-1800111109 for other services-18001234-SBI.", "SBI", Sources.SMS, 0)!!
    assertEquals(4500L, t.amountPaise)
  }

  @Test
  fun parseReturnsNullForIgnored() {
    assertNull(TxParser.parse("456789 is your OTP. Do not share.", "X", Sources.SMS, 0))
  }

  @Test
  fun amountFormats() {
    assertEquals(50000L, TxParser.toPaise("500"))
    assertEquals(125050L, TxParser.toPaise("1,250.50"))
    assertEquals(10000000L, TxParser.toPaise("1,00,000"))
    assertEquals(4550L, TxParser.toPaise("45.5"))
    assertTrue(TxParser.looksMoney("Rs.500 something"))
    assertTrue(TxParser.looksMoney("INR 1,250.50"))
    assertTrue(TxParser.looksMoney("₹1,250"))
    assertTrue(TxParser.looksMoney("A/C X6337 debited by 45.00"))
  }
}

package expo.modules.paishenative.matching

import expo.modules.paishenative.logic.Dedupe
import expo.modules.paishenative.logic.ExistingTx
import expo.modules.paishenative.logic.Sources
import expo.modules.paishenative.logic.TxParser
import expo.modules.paishenative.logic.TxType
import org.junit.Assert.assertNotNull
import org.junit.Test

/** The main bug: bank SMS first, the UPI app's notification late. One payment, saved twice. All data invented. */
class MainBugTest {
  private val t0 = 1_800_000_000_000L
  private val sms = "Dear UPI user A/C X1111 debited by 45.00 on date 01Jan27 trf to FAKE TEA Refno 700000000001 If not u? call-1800000000-SBI"

  @Test
  fun `notification 5 minutes after the SMS is the same payment`() {
    val first = TxParser.parse(sms, "VM-SBIUPI", Sources.SMS, t0)!!
    val late = TxParser.parse("Paid ₹45 to Fake Tea", "com.google.android.apps.nbu.paisa.user", Sources.NOTIFICATION, t0 + 5 * 60_000)!!
    val saved = ExistingTx(1, TxType.DEBIT, first.amountPaise, first.time, first.upiRef, Sources.SMS)
    assertNotNull("saved twice: no match 5 minutes later", Dedupe.findDuplicate(late, listOf(saved)))
  }
}

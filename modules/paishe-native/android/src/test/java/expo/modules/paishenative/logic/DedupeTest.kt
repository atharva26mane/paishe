package expo.modules.paishenative.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DedupeTest {
  private fun tx(type: TxType, paise: Long, time: Long, ref: String?, source: String) =
    ParsedTx(type, paise, null, null, ref, null, "", source, null, time)

  private val sms = ExistingTx(1, TxType.DEBIT, 4500, 1_000_000, "051484319274", Sources.SMS)

  @Test fun sameRefSameType() = assertEquals(1L, Dedupe.findDuplicate(tx(TxType.DEBIT, 4500, 9_000_000, "051484319274", Sources.NOTIFICATION), listOf(sms)))
  @Test fun refundWithSameRefIsNotDuplicate() = assertNull(Dedupe.findDuplicate(tx(TxType.REFUND, 4500, 1_000_000, "051484319274", Sources.SMS), listOf(sms)))
  @Test fun notificationWithoutRefWithin3Min() = assertEquals(1L, Dedupe.findDuplicate(tx(TxType.DEBIT, 4500, 1_000_000 + 170_000, null, Sources.NOTIFICATION), listOf(sms)))
  @Test fun notificationAfter4MinIsNew() = assertNull(Dedupe.findDuplicate(tx(TxType.DEBIT, 4500, 1_000_000 + 240_000, null, Sources.NOTIFICATION), listOf(sms)))
  @Test fun twoSmsSameAmountAreTwoPayments() = assertNull(Dedupe.findDuplicate(tx(TxType.DEBIT, 4500, 1_000_060, null, Sources.SMS), listOf(sms)))
  @Test fun differentRefsNeverMerge() = assertNull(Dedupe.findDuplicate(tx(TxType.DEBIT, 4500, 1_000_060, "999999999999", Sources.NOTIFICATION), listOf(sms)))
  @Test fun differentAmountIsNew() = assertNull(Dedupe.findDuplicate(tx(TxType.DEBIT, 4600, 1_000_060, null, Sources.NOTIFICATION), listOf(sms)))
  @Test fun hashIgnoresSpacing() = assertEquals(Dedupe.messageHash("SMS", "AX-SBI", "Rs 45  debited"), Dedupe.messageHash("SMS", "AX-SBI", "rs 45 debited"))
  @Test fun hashDependsOnSender() = assertNotEquals(Dedupe.messageHash("SMS", "A", "x"), Dedupe.messageHash("SMS", "B", "x"))
}

class MoneyTest {
  @Test fun formats() {
    assertEquals("₹45", Money.format(4500))
    assertEquals("₹1,250.50", Money.format(125050))
    assertEquals("₹1,00,000", Money.format(10000000))
    assertEquals("₹12,34,567.05", Money.format(123456705))
    assertEquals("₹999", Money.format(99900))
  }
  @Test fun headlines() {
    assertEquals("₹450 paid to Swiggy", Money.headline(TxType.DEBIT, 45000, "Swiggy"))
    assertEquals("₹30,000 received from ACME", Money.headline(TxType.CREDIT, 3000000, "ACME"))
    assertEquals("₹200 refund from Amazon", Money.headline(TxType.REFUND, 20000, "Amazon"))
    assertEquals("₹45 paid", Money.headline(TxType.DEBIT, 4500, null))
  }
  @Test fun parseInput() {
    assertEquals(125050L, Money.parseInput("1,250.5"))
    assertEquals(null, Money.parseInput("abc"))
    assertEquals(null, Money.parseInput("0"))
  }
  @Test fun ownNames() {
    assertTrue(OwnNames.matches("ATHARVA M MANE", listOf("Atharva M Mane")))
    assertTrue(OwnNames.matches("Mr ATHARVA MANE", listOf("atharva mane")))
    assertTrue(!OwnNames.matches("Swiggy", listOf("atharva mane")))
    assertTrue(!OwnNames.matches(null, listOf("atharva mane")))
  }
  @Test fun whatsapp() {
    assertTrue(NotifFilter.isWhatsAppPayment("WhatsApp", "You sent ₹100 to XXXX XXXX", false))
    assertTrue(NotifFilter.isWhatsAppPayment("XXXX XXXX", "XXXX XXXX sent you ₹300", false))
    assertTrue(!NotifFilter.isWhatsAppPayment("XXXX XXXX", "bro send me ₹500 for dinner", false))
    assertTrue(!NotifFilter.isWhatsAppPayment("XXXX XXXX", "You sent ₹100 to XXXX XXXX", true))
    assertTrue(!NotifFilter.isWhatsAppPayment("Group", "hi all", false))
  }
}

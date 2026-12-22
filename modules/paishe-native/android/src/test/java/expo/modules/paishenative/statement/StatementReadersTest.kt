package expo.modules.paishenative.statement

import expo.modules.paishenative.logic.TxType
import expo.modules.paishenative.statement.logic.GPayReader
import expo.modules.paishenative.statement.logic.PhonePeReader
import expo.modules.paishenative.statement.logic.RowStatus
import expo.modules.paishenative.statement.logic.StatementApp
import expo.modules.paishenative.statement.logic.StatementReaders
import expo.modules.paishenative.statement.logic.TextRow
import expo.modules.paishenative.statement.logic.TimePrecision
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Made-up statements in the same layout as the real files (as PdfLines gives them: one TextRow per
 * line, cells split at wide gaps). Names, numbers and refs here are all invented.
 */
private var n = 0
private fun line(page: Int, vararg cells: String) = TextRow(++n, cells.toList(), page)
private val IST: ZoneId = ZoneId.of("Asia/Kolkata")
private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).atZone(IST).toInstant().toEpochMilli()

class PhonePeReaderTest {
  private fun file(): List<TextRow> {
    n = 0
    return listOf(
      line(1, "Transaction Statement for 9000000001"),
      line(1, "01 Nov, 2026 - 30 Nov, 2026"),
      line(1, "Date", "Transaction Details", "Type", "Amount"),
      line(1, "Nov 30, 2026", "Paid to Tea Corner  ☕", "DEBIT", "₹1"),
      line(1, "09:05 pm", "Transaction ID T2611302105000000000001"),
      line(1, "UTR No. 100000000001"),
      line(1, "Paid by", "XXXXXX1111"),
      line(1, "Nov 29, 2026", "Received from Fake Friend One", "CREDIT", "₹2,000"),
      line(1, "08:01 am", "Transaction ID T2611290801000000000002"),
      line(1, "UTR No. 100000000002"),
      line(1, "Credited to", "XXXXXX1111"),
      line(1, "Page 1 of 2"),
      line(1, "This is a system generated statement. For any queries, contact us at https://example.invalid/statement."),
      // page 2: a name long enough to touch DEBIT, and another that wraps onto the time line
      line(2, "Date", "Transaction Details", "Type", "Amount"),
      line(2, "Nov 28, 2026", "Paid to SOME VERY LONG MADE UP SHOP NAME PRIVATE DEBIT", "₹320.1"),
      line(2, "11:29 pm", "Transaction ID T2611282329000000000003"),
      line(2, "UTR No. 100000000003"),
      line(2, "Paid by", "XXXXXXXXXX22"),
      line(2, "Nov 27, 2026", "Paid to FIRSTNAME MIDDLENAME SURNAME", "DEBIT", "₹560"),
      line(2, "10:26 pm", "AND SONS GENERAL STORES"),
      line(2, "Transaction ID T2611272226000000000004"),
      line(2, "UTR No. 100000000004"),
      line(2, "Paid by", "XXXXXX1111"),
      line(2, "Nov 26, 2026", "Mobile recharged 9000000001", "DEBIT", "₹299"),
      line(2, "07:15 am", "Transaction ID NB2611260715000000000005"),
      line(2, "UTR No. 100000000005"),
      line(2, "Fake Prepaid Reference ID 10000000005"),
      line(2, "Paid by", "XXXXXX1111"),
      line(2, "Nov 25, 2026", "Transfer to Me Myself", "DEBIT", "₹5,000"),
      line(2, "06:00 pm", "Transaction ID T2611251800000000000006"),
      line(2, "UTR No. 100000000006"),
      line(2, "Paid by", "XXXXXX1111"),
      line(2, "Nov 24, 2026", "Paid to Broken Amount Shop", "DEBIT", "₹1,2,3"),
      line(2, "Nov 23, 2026", "Paid to Missing Type Shop", "₹50"),
      line(2, "Page 2 of 2"),
      line(2, "Disclaimer : Do not fall prey to fictitious offers"),
    )
  }

  private val read get() = StatementReaders.read(file(), IST)!!

  @Test fun detectsPhonePe() = assertEquals(StatementApp.PHONEPE, StatementReaders.detect(file()))

  @Test fun readsEveryGoodPayment() {
    val r = read
    assertEquals(6, r.rows.size)
    val tea = r.rows[0]
    assertEquals(TxType.DEBIT, tea.type)
    assertEquals(100L, tea.amountPaise)
    assertEquals(at(2026, 11, 30, 21, 5), tea.time)
    assertEquals(TimePrecision.MINUTE, tea.timePrecision)
    assertEquals("Tea Corner ☕", tea.name)
    assertEquals("100000000001", tea.utr)
    assertEquals("T2611302105000000000001", tea.txnId)
    assertEquals("1111", tea.accountLast4)
    assertTrue(tea.raw.contains("UTR No. 100000000001"))
  }

  @Test fun creditIsMoneyIn() {
    val r = read.rows[1]
    assertEquals(TxType.CREDIT, r.type)
    assertEquals(200000L, r.amountPaise)
    assertEquals("Fake Friend One", r.name)
  }

  @Test fun longNameTouchingTypeColumn() {
    val r = read.rows[2]
    assertEquals(32010L, r.amountPaise)
    assertEquals("SOME VERY LONG MADE UP SHOP NAME PRIVATE", r.name)
    assertEquals("22", r.accountLast4)
  }

  @Test fun wrappedNameIsJoined() {
    val r = read.rows[3]
    assertEquals("FIRSTNAME MIDDLENAME SURNAME AND SONS GENERAL STORES", r.name)
    assertEquals(at(2026, 11, 27, 22, 26), r.time)
    assertEquals("T2611272226000000000004", r.txnId)
  }

  @Test fun rechargeAndTransfer() {
    val r = read.rows
    assertEquals("Mobile recharge", r[4].name)
    assertEquals("NB2611260715000000000005", r[4].txnId)
    assertEquals("Me Myself", r[5].name)
    assertEquals(TxType.DEBIT, r[5].type)
  }

  @Test fun unreadableLinesAreShownNotGuessed() {
    val issues = read.issues
    assertEquals(2, issues.size)
    assertEquals(2, issues[0].page)
    assertTrue(issues[0].text.contains("Broken Amount Shop"))
    assertTrue(issues[1].text.contains("Missing Type Shop"))
  }

  @Test fun failedPaymentIsMarked() {
    n = 0
    val rows = listOf(
      line(1, "Transaction Statement for 9000000001"),
      line(1, "Date", "Transaction Details", "Type", "Amount"),
      line(1, "Nov 30, 2026", "Paid to Tea Corner", "DEBIT", "₹10"),
      line(1, "09:05 pm", "Transaction ID T1"),
      line(1, "UTR No. 100000000009"),
      line(1, "Failed"),
    )
    assertEquals(RowStatus.FAILED, PhonePeReader.read(rows, IST).rows.single().status)
  }
}

class GPayReaderTest {
  private fun file(): List<TextRow> {
    n = 0
    return listOf(
      line(1, "Transaction statement"),
      line(1, "9000000001, someone@example.invalid"),
      line(1, "Transaction statement period", "Sent", "Received"),
      line(1, "01 November 2026 - 30 November 2026", "₹3,050", "₹175"),
      line(1, "Date & time", "Transaction details", "Amount"),
      line(1, "08 Nov, 2026", "Received from Fake Friend Two", "₹175"),
      line(1, "07:44 PM", "UPI reference number: 200000000001"),
      line(1, "Paid to Fake Bank of India 3333"),
      line(1, "20 Nov, 2026", "Paid to Fake Person", "₹3,000"),
      line(1, "08:28 PM", "UPI reference number: 200000000002"),
      line(1, "Paid by Fake Bank of India 3333"),
      line(1, "24 Nov, 2026", "Paid to A REALLY LONG FAKE LAUNDRY", "₹50"),
      line(1, "01:47 PM", "SHOP NAME"),
      line(1, "UPI reference number: 200000000003"),
      line(1, "Paid by Fake Bank of India 3333"),
      line(1, "25 Nov, 2026", "Something new happened", "₹10"),
      line(1, "02:00 PM", "UPI reference number: 200000000004"),
      line(1, "26 Nov, 2026", "Paid to No Amount Here"),
      line(1, "Note: This statement reflects payments made by you on the Google Pay app."),
      line(1, "Page 1 of 1"),
    )
  }

  private val read get() = StatementReaders.read(file(), IST)!!

  @Test fun detectsGPay() = assertEquals(StatementApp.GPAY, StatementReaders.detect(file()))

  @Test fun readsPayments() {
    val r = read.rows
    assertEquals(3, r.size)
    assertEquals(TxType.CREDIT, r[0].type)
    assertEquals(17500L, r[0].amountPaise)
    assertEquals("Fake Friend Two", r[0].name)
    assertEquals("200000000001", r[0].utr)
    assertEquals("3333", r[0].accountLast4)
    assertEquals(at(2026, 11, 8, 19, 44), r[0].time)
    assertNull(r[0].txnId)
    assertEquals(TxType.DEBIT, r[1].type)
    assertEquals(300000L, r[1].amountPaise)
  }

  @Test fun wrappedNameIsJoined() = assertEquals("A REALLY LONG FAKE LAUNDRY SHOP NAME", read.rows[2].name)

  @Test fun unknownDirectionAndMissingAmountAreIssues() {
    val issues = read.issues
    assertEquals(2, issues.size)
    assertTrue(issues[0].reason.contains("money in or out"))
    assertTrue(issues[1].text.contains("No Amount Here"))
  }

  @Test fun fileTotalsAreRead() {
    assertEquals(305000L, read.fileSentPaise)
    assertEquals(17500L, read.fileReceivedPaise)
  }
}

class AmountTest {
  @Test fun amounts() {
    assertEquals(100L, StatementReaders.amount("₹1"))
    assertEquals(32010L, StatementReaders.amount("₹320.1"))
    assertEquals(12345678L, StatementReaders.amount("₹1,23,456.78"))
    assertNull(StatementReaders.amount("₹1,2,3"))
    assertNull(StatementReaders.amount("₹"))
    assertNull(StatementReaders.amount("₹0"))
    assertNull(StatementReaders.amount("12abc"))
  }

  @Test fun notAStatement() {
    n = 0
    assertNull(StatementReaders.read(listOf(line(1, "Hello"), line(1, "World")), IST))
  }
}

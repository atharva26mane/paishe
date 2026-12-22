package expo.modules.paishenative.statement

import expo.modules.paishenative.logic.TxType
import expo.modules.paishenative.statement.logic.Csv
import expo.modules.paishenative.statement.logic.FileKind
import expo.modules.paishenative.statement.logic.FileSniff
import expo.modules.paishenative.statement.logic.KnownTx
import expo.modules.paishenative.statement.logic.PdfLines
import expo.modules.paishenative.statement.logic.PdfPiece
import expo.modules.paishenative.statement.logic.RowMatch
import expo.modules.paishenative.statement.logic.RowStatus
import expo.modules.paishenative.statement.logic.StatementApp
import expo.modules.paishenative.statement.logic.StatementMatch
import expo.modules.paishenative.statement.logic.StatementRow
import expo.modules.paishenative.statement.logic.TimePrecision
import expo.modules.paishenative.statement.logic.Xlsx
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** All data here is made up. Never put a real statement in the repo. */
class StatementMatchTest {
  private val t0 = 1_766_000_000_000L
  private val min = 60_000L

  private fun row(
    type: TxType = TxType.DEBIT, paise: Long = 12000, time: Long = t0, utr: String? = "400011112222",
    txn: String? = "T2612220001", name: String? = "Chai Point", status: RowStatus = RowStatus.SUCCESS,
    line: Int = 1, precision: TimePrecision = TimePrecision.MINUTE,
  ) = StatementRow(StatementApp.PHONEPE, line, type, paise, time, precision, name, utr, txn, "1234", status)

  private fun known(
    id: Long = 7, type: TxType = TxType.DEBIT, paise: Long = 12000, time: Long = t0 + min, ref: String? = "400011112222",
    merchant: String? = "chaipoint@ybl", acct: String? = null, txn: String? = null, edited: Set<String> = emptySet(),
  ) = KnownTx(id, type, paise, time, ref, txn, merchant, acct, edited)

  @Test fun utrMatchIsSameAndFillsMissingDetails() {
    val m = StatementMatch.matchAll(listOf(row()), listOf(known())).single() as RowMatch.Same
    assertEquals(7L, m.txId)
    assertEquals("Chai Point", m.fills["merchant"])
    assertEquals("1234", m.fills["account_last4"])
    assertEquals("T2612220001", m.fills["txn_id"])
    assertFalse(m.fills.containsKey("upi_ref"))
  }

  @Test fun utrMatchNeverOverwritesHandEdits() {
    val m = StatementMatch.matchAll(listOf(row()), listOf(known(merchant = "tea", edited = setOf("merchant")))).single() as RowMatch.Same
    assertFalse(m.fills.containsKey("merchant"))
  }

  @Test fun goodExistingNameIsKept() {
    val m = StatementMatch.matchAll(listOf(row(name = "CHAI POINT BLR")), listOf(known(merchant = "Chai Point"))).single() as RowMatch.Same
    assertFalse(m.fills.containsKey("merchant"))
  }

  @Test fun utrMatchesEvenWhenTimesAreFarApart() {
    val m = StatementMatch.matchAll(listOf(row()), listOf(known(time = t0 + 600 * min)))
    assertTrue(m.single() is RowMatch.Same)
  }

  @Test fun receivedMatchesRefundWithSameRef() {
    val m = StatementMatch.matchAll(listOf(row(type = TxType.CREDIT)), listOf(known(type = TxType.REFUND)))
    assertTrue(m.single() is RowMatch.Same)
  }

  @Test fun refundWithOriginalRefDoesNotMatchTheDebit() {
    val m = StatementMatch.matchAll(listOf(row(type = TxType.CREDIT)), listOf(known(type = TxType.DEBIT)))
    assertTrue(m.single() is RowMatch.New)
  }

  @Test fun noRefSameAmountAndTimeIsPossible() {
    val m = StatementMatch.matchAll(listOf(row(utr = null, txn = null)), listOf(known(ref = null)))
    assertEquals(7L, (m.single() as RowMatch.Possible).txId)
  }

  @Test fun differentRefsAreNeverPaired() {
    val m = StatementMatch.matchAll(listOf(row()), listOf(known(ref = "999999999999")))
    assertTrue(m.single() is RowMatch.New)
  }

  @Test fun outsideWindowIsNew() {
    val m = StatementMatch.matchAll(listOf(row(utr = null)), listOf(known(ref = null, time = t0 + 5 * min)))
    assertTrue(m.single() is RowMatch.New)
  }

  @Test fun dateOnlyRowsMatchSameDayAsPossible() {
    val m = StatementMatch.matchAll(
      listOf(row(utr = null, precision = TimePrecision.DAY)),
      listOf(known(ref = null, time = t0 + 120 * min)),
      dayOf = { it / (24 * 60 * min) },
    )
    assertTrue(m.single() is RowMatch.Possible)
  }

  @Test fun failedPaymentsAreLeftOut() {
    assertTrue(StatementMatch.matchAll(listOf(row(status = RowStatus.FAILED)), emptyList()).single() is RowMatch.Failed)
  }

  @Test fun oneSaved_paymentMatchesOnlyOneRow() {
    val rows = listOf(row(utr = null, txn = null, line = 1), row(utr = null, txn = null, line = 2, time = t0 + 30_000))
    val m = StatementMatch.matchAll(rows, listOf(known(ref = null)))
    assertTrue(m[0] is RowMatch.Possible)
    assertTrue(m[1] is RowMatch.New)
  }

  @Test fun repeatedLineInSameFileCountsOnce() {
    val m = StatementMatch.matchAll(listOf(row(line = 3), row(line = 9)), emptyList())
    assertTrue(m[0] is RowMatch.New)
    assertEquals(3, (m[1] as RowMatch.RepeatInFile).firstLineNo)
  }

  @Test fun importingSameFileTwiceAddsNothing() {
    val rows = (1..50).map { i -> row(line = i, utr = "40001111%04d".format(i), txn = "T%010d".format(i), time = t0 + i * 10 * min) }
    val first = StatementMatch.matchAll(rows, emptyList())
    assertTrue(first.all { it is RowMatch.New })
    // what Import would have saved
    val saved = rows.mapIndexed { i, r -> KnownTx(i + 100L, r.type, r.amountPaise, r.time, r.utr, r.txnId, r.name, r.accountLast4) }
    val second = StatementMatch.matchAll(rows, saved)
    assertTrue(second.all { it is RowMatch.Same && it.fills.isEmpty() })
  }

  @Test fun txnIdMatchesWhenUtrMissing() {
    val m = StatementMatch.matchAll(listOf(row(utr = null)), listOf(known(ref = null, txn = "T2612220001", time = t0 + 900 * min)))
    assertTrue(m.single() is RowMatch.Same)
  }

  @Test fun poorNames() {
    assertTrue(StatementMatch.isPoorName(null))
    assertTrue(StatementMatch.isPoorName("Unknown SBI"))
    assertTrue(StatementMatch.isPoorName("paytmqr281005050101@paytm"))
    assertTrue(StatementMatch.isPoorName("Q81726354"))
    assertFalse(StatementMatch.isPoorName("Swiggy"))
  }
}

class TableTextTest {
  @Test fun sniff() {
    assertEquals(FileKind.PDF, FileSniff.kind("%PDF-1.7".toByteArray()))
    assertEquals(FileKind.XLSX, FileSniff.kind(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1)))
    assertEquals(FileKind.LOCKED_OFFICE, FileSniff.kind(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())))
    assertEquals(FileKind.CSV, FileSniff.kind("Date,Amount\n".toByteArray()))
  }

  @Test fun csvQuotesAndLineNumbers() {
    val rows = Csv.read("\uFEFFDate,Name,Amount\n\n01-12-2026,\"Shop, Ltd\",\"1,250.50\"\n02-12-2026,\"Say \"\"hi\"\"\",45\n")
    assertEquals(3, rows.size)
    assertEquals(listOf("01-12-2026", "Shop, Ltd", "1,250.50"), rows[1].cells)
    assertEquals(3, rows[1].lineNo)
    assertEquals("Say \"hi\"", rows[2].cells[1])
  }

  @Test fun xlsxFirstSheetWithSharedStrings() {
    val bytes = zip(
      "xl/workbook.xml" to """<workbook xmlns:r="x"><sheets><sheet name="S" r:id="rId1"/></sheets></workbook>""",
      "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>""",
      "xl/sharedStrings.xml" to """<sst><si><t>Date</t></si><si><t>Amount</t></si><si><r><t>Tea </t></r><r><t>Stall</t></r></si></sst>""",
      "xl/worksheets/sheet1.xml" to """<worksheet><sheetData>
        <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>
        <row r="2"><c r="A2"><v>46013</v></c><c r="C2" t="s"><v>2</v></c><c r="B2"><v>45.5</v></c></row>
        <row r="3"><c r="A3" t="inlineStr"><is><t>x</t></is></c></row>
      </sheetData></worksheet>""",
    )
    val rows = Xlsx.read(bytes)
    assertEquals(listOf("Date", "Amount"), rows[0].cells)
    assertEquals(listOf("46013", "45.5", "Tea Stall"), rows[1].cells)
    assertEquals(2, rows[1].lineNo)
    assertEquals(listOf("x"), rows[2].cells)
  }

  @Test fun pdfPiecesBecomeLinesAndCells() {
    val pieces = listOf(
      PdfPiece(1, 300f, 100.5f, 340f, "₹120"),
      PdfPiece(1, 20f, 100f, 70f, "Dec 01"),
      PdfPiece(1, 100f, 101f, 140f, "Paid to"),
      PdfPiece(1, 141f, 101f, 200f, "Chai Point"),
      PdfPiece(1, 20f, 115f, 70f, "08:15 am"),
      PdfPiece(2, 20f, 50f, 70f, "Dec 02"),
    )
    val lines = PdfLines.group(pieces)
    assertEquals(3, lines.size)
    assertEquals(listOf("Dec 01", "Paid to Chai Point", "₹120"), lines[0].cells)
    assertEquals(listOf("08:15 am"), lines[1].cells)
    assertEquals(2, lines[2].page)
    assertEquals(3, lines[2].lineNo)
  }

  private fun zip(vararg files: Pair<String, String>): ByteArray {
    val bos = ByteArrayOutputStream()
    ZipOutputStream(bos).use { z -> files.forEach { (n, c) -> z.putNextEntry(ZipEntry(n)); z.write(c.toByteArray()); z.closeEntry() } }
    return bos.toByteArray()
  }
}

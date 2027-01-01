package expo.modules.paishenative.statement

import expo.modules.paishenative.ledger.Ledger
import expo.modules.paishenative.logic.TxType
import expo.modules.paishenative.statement.logic.Csv
import expo.modules.paishenative.statement.logic.FileKind
import expo.modules.paishenative.statement.logic.FileSniff
import expo.modules.paishenative.statement.logic.PdfLines
import expo.modules.paishenative.statement.logic.PdfPiece
import expo.modules.paishenative.statement.logic.PrivateFiles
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

/** All data here is made up. Never put a real statement in the repo. Matching itself: ledger tests. */
class StatementMatchTest {
  private val t0 = 1_766_000_000_000L

  private fun row(line: Int, utr: String? = "400011112222", txn: String? = "T2612220001", status: RowStatus = RowStatus.SUCCESS, type: TxType = TxType.DEBIT) =
    StatementRow(StatementApp.PHONEPE, line, type, 12000, t0, TimePrecision.MINUTE, "Chai Point", utr, txn, "1234", status)

  @Test fun repeatedLineInSameFileCountsOnce() = assertEquals(mapOf(9 to 3), StatementMatch.repeats(listOf(row(3), row(9))))

  @Test fun aRefundWithTheSameRefIsNotARepeat() =
    assertEquals(emptyMap<Int, Int>(), StatementMatch.repeats(listOf(row(3), row(4, type = TxType.CREDIT))))

  @Test fun linesWithoutAnyNumberAreBothKept() =
    assertEquals(emptyMap<Int, Int>(), StatementMatch.repeats(listOf(row(3, null, null), row(4, null, null))))

  @Test fun failedLinesAreNotRepeats() =
    assertEquals(emptyMap<Int, Int>(), StatementMatch.repeats(listOf(row(3, status = RowStatus.FAILED), row(4))))

  @Test fun poorNames() {
    assertTrue(Ledger.isPoorName(null))
    assertTrue(Ledger.isPoorName("Unknown SBI"))
    assertTrue(Ledger.isPoorName("paytmqr281005050101@paytm"))
    assertTrue(Ledger.isPoorName("Q81726354"))
    assertFalse(Ledger.isPoorName("Swiggy"))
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

  @Test fun aSmallFileThatUnpacksToTooMuchIsRefused() {
    for (part in listOf("xl/worksheets/sheet1.xml", "docProps/junk.bin")) {
      val bomb = zip(part to "0".repeat(3_000_000))
      assertTrue(bomb.size < 50_000)
      val e = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { Xlsx.read(bomb, maxUnpacked = 2_000_000) }
      assertEquals("TOO_BIG", e.message)
    }
  }

  @Test fun onlyFilesInTheStatementFolderAreOpened() {
    val dir = java.nio.file.Files.createTempDirectory("statements").toFile()
    assertTrue(PrivateFiles.isIn(dir, "$dir/in-1.pdf"))
    assertFalse(PrivateFiles.isIn(dir, "$dir/../SQLite/paishe.db"))
    assertFalse(PrivateFiles.isIn(dir, "/data/data/com.paishe.app/files/SQLite/paishe.db"))
    assertFalse(PrivateFiles.isIn(dir, "$dir-other/in-1.pdf"))
    assertFalse(PrivateFiles.isIn(dir, ""))
    dir.delete()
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

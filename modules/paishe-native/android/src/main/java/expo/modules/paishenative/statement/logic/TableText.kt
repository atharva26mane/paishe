package expo.modules.paishenative.statement.logic

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * Layout-free reading of statement files into plain rows of cells. No Android imports.
 * The PhonePe / Google Pay readers (which know each layout) work on these rows.
 */

enum class FileKind { PDF, XLSX, LOCKED_OFFICE, CSV, UNKNOWN }

/** One line of the file: its number (1-based) and its cells, left to right. */
data class TextRow(val lineNo: Int, val cells: List<String>, val page: Int = 1) {
  val text: String get() = cells.joinToString(" ")
}

object PrivateFiles {
  /** True only for a file directly inside [dir]. "../" and links that lead out of it don't count. */
  fun isIn(dir: File, path: String): Boolean = try {
    File(path).canonicalFile.parentFile == dir.canonicalFile
  } catch (_: Exception) {
    false
  }
}

object FileSniff {
  fun kind(head: ByteArray): FileKind {
    fun starts(vararg b: Int) = head.size >= b.size && b.indices.all { (head[it].toInt() and 0xFF) == b[it] }
    return when {
      starts(0x25, 0x50, 0x44, 0x46) -> FileKind.PDF // %PDF
      starts(0x50, 0x4B, 0x03, 0x04) -> FileKind.XLSX // zip (xlsx)
      // OLE compound file: an old .xls, or an .xlsx locked with a password. Both need a reader we don't ship.
      starts(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1) -> FileKind.LOCKED_OFFICE
      head.isNotEmpty() && head.take(512).none { it.toInt() == 0 } -> FileKind.CSV
      else -> FileKind.UNKNOWN
    }
  }
}

object Csv {
  /** RFC 4180: commas, quotes, "" inside quotes, newlines inside quotes. Blank lines are skipped. */
  fun read(text: String): List<TextRow> {
    val rows = ArrayList<TextRow>()
    var cells = ArrayList<String>()
    val cell = StringBuilder()
    var inQuotes = false
    var line = 1
    var rowStart = 1
    var i = 0
    val s = text.removePrefix("\uFEFF")
    fun endRow() {
      cells.add(cell.toString().trim()); cell.setLength(0)
      if (cells.any { it.isNotEmpty() }) rows.add(TextRow(rowStart, cells))
      cells = ArrayList()
    }
    while (i < s.length) {
      val c = s[i]
      if (inQuotes) {
        when {
          c == '"' && i + 1 < s.length && s[i + 1] == '"' -> { cell.append('"'); i++ }
          c == '"' -> inQuotes = false
          else -> { if (c == '\n') line++; cell.append(c) }
        }
      } else {
        when (c) {
          '"' -> inQuotes = true
          ',' -> { cells.add(cell.toString().trim()); cell.setLength(0) }
          '\r' -> {}
          '\n' -> { endRow(); line++; rowStart = line }
          else -> cell.append(c)
        }
      }
      i++
    }
    if (cell.isNotEmpty() || cells.isNotEmpty()) endRow()
    return rows
  }
}

object Xlsx {
  /** A real statement unpacks to a few MB at most. A small file can be made to unpack to gigabytes. */
  const val MAX_UNPACKED = 50L * 1024 * 1024

  /** Reads the first sheet. Numbers stay as written (dates as Excel serial numbers). Throws "TOO_BIG". */
  fun read(bytes: ByteArray, maxUnpacked: Long = MAX_UNPACKED): List<TextRow> {
    var unpacked = 0L
    val files = HashMap<String, ByteArray>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
      while (true) {
        val e = z.nextEntry ?: break
        val n = e.name
        val wanted = n == "xl/sharedStrings.xml" || n == "xl/workbook.xml" || n == "xl/_rels/workbook.xml.rels" ||
          n.startsWith("xl/worksheets/sheet")
        // parts that aren't needed are unpacked too (a zip stream can't skip them), so they count as well
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
          val got = z.read(buf)
          if (got < 0) break
          unpacked += got
          if (unpacked > maxUnpacked) throw IllegalArgumentException("TOO_BIG")
          if (wanted) out.write(buf, 0, got)
        }
        if (wanted) files[n] = out.toByteArray()
      }
    }
    val shared = files["xl/sharedStrings.xml"]?.let { sharedStrings(it) } ?: emptyList()
    val sheetPath = firstSheetPath(files) ?: files.keys.filter { it.startsWith("xl/worksheets/sheet") }.minOrNull()
      ?: return emptyList()
    val doc = parse(files[sheetPath] ?: return emptyList())
    val out = ArrayList<TextRow>()
    val rowNodes = doc.getElementsByTagName("row")
    for (r in 0 until rowNodes.length) {
      val row = rowNodes.item(r) as Element
      val rowNo = row.getAttribute("r").toIntOrNull() ?: (r + 1)
      val cells = sortedMapOf<Int, String>()
      val cNodes = row.getElementsByTagName("c")
      for (c in 0 until cNodes.length) {
        val cell = cNodes.item(c) as Element
        val col = colIndex(cell.getAttribute("r")) ?: cells.size
        val t = cell.getAttribute("t")
        val v = firstText(cell, "v")
        val value = when (t) {
          "s" -> v?.toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
          "inlineStr" -> allText(cell, "t")
          else -> v ?: ""
        }
        cells[col] = value.trim()
      }
      if (cells.values.any { it.isNotEmpty() }) {
        val maxCol = cells.keys.maxOrNull() ?: 0
        out.add(TextRow(rowNo, (0..maxCol).map { cells[it] ?: "" }))
      }
    }
    return out
  }

  private fun parse(b: ByteArray) = DocumentBuilderFactory.newInstance().apply {
    isNamespaceAware = false
    // No external entities / DTDs: the file may come from anywhere.
    try { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Exception) {}
    isExpandEntityReferences = false
  }.newDocumentBuilder().parse(ByteArrayInputStream(b))

  private fun sharedStrings(b: ByteArray): List<String> {
    val doc = parse(b)
    val si = doc.getElementsByTagName("si")
    return (0 until si.length).map { allText(si.item(it) as Element, "t") }
  }

  private fun firstSheetPath(files: Map<String, ByteArray>): String? {
    val wb = files["xl/workbook.xml"] ?: return null
    val rels = files["xl/_rels/workbook.xml.rels"] ?: return null
    val sheet = parse(wb).getElementsByTagName("sheet").item(0) as? Element ?: return null
    val rid = sheet.getAttribute("r:id").ifEmpty { return null }
    val relNodes = parse(rels).getElementsByTagName("Relationship")
    for (i in 0 until relNodes.length) {
      val r = relNodes.item(i) as Element
      if (r.getAttribute("Id") == rid) {
        val target = r.getAttribute("Target").removePrefix("/").removePrefix("xl/")
        return "xl/$target"
      }
    }
    return null
  }

  private fun firstText(e: Element, tag: String): String? = e.getElementsByTagName(tag).item(0)?.textContent

  private fun allText(e: Element, tag: String): String {
    val nodes = e.getElementsByTagName(tag)
    return (0 until nodes.length).joinToString("") { nodes.item(it).textContent ?: "" }
  }

  /** "B12" -> 1 */
  fun colIndex(ref: String): Int? {
    val letters = ref.takeWhile { it.isLetter() }.uppercase()
    if (letters.isEmpty()) return null
    return letters.fold(0) { acc, ch -> acc * 26 + (ch - 'A' + 1) } - 1
  }
}

/** A piece of text on a PDF page, as the PDF library gives it. y grows downwards. */
data class PdfPiece(val page: Int, val x: Float, val y: Float, val endX: Float, val text: String)

object PdfLines {
  /**
   * Puts PDF text pieces back into lines (same height on the page) and cells (a wide gap starts
   * a new cell). The layout readers then decide what each cell means.
   */
  fun group(pieces: List<PdfPiece>, lineTolerance: Float = 3f, cellGap: Float = 12f): List<TextRow> {
    val out = ArrayList<TextRow>()
    var lineNo = 0
    for ((page, onPage) in pieces.filter { it.text.isNotBlank() }.groupBy { it.page }.toSortedMap()) {
      val sorted = onPage.sortedWith(compareBy({ it.y }, { it.x }))
      val lines = ArrayList<MutableList<PdfPiece>>()
      for (p in sorted) {
        val last = lines.lastOrNull()
        if (last != null && kotlin.math.abs(last.first().y - p.y) <= lineTolerance) last.add(p) else lines.add(mutableListOf(p))
      }
      for (l in lines) {
        val cells = ArrayList<String>()
        val cell = StringBuilder()
        var prevEnd = Float.NaN
        for (p in l.sortedBy { it.x }) {
          if (!prevEnd.isNaN() && p.x - prevEnd > cellGap) { cells.add(cell.toString().trim()); cell.setLength(0) }
          else if (cell.isNotEmpty() && !prevEnd.isNaN() && p.x - prevEnd > 0.5f) cell.append(' ')
          cell.append(p.text)
          prevEnd = p.endX
        }
        cells.add(cell.toString().trim())
        lineNo++
        out.add(TextRow(lineNo, cells.filter { it.isNotEmpty() }, page))
      }
    }
    return out
  }
}

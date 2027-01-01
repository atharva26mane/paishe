package expo.modules.paishenative.statement

import android.content.Context
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import expo.modules.paishenative.statement.logic.Csv
import expo.modules.paishenative.statement.logic.FileKind
import expo.modules.paishenative.statement.logic.FileSniff
import expo.modules.paishenative.statement.logic.PdfLines
import expo.modules.paishenative.statement.logic.PdfPiece
import expo.modules.paishenative.statement.logic.PrivateFiles
import expo.modules.paishenative.statement.logic.TextRow
import expo.modules.paishenative.statement.logic.Xlsx
import java.io.File

/**
 * Statement files on the phone, fully offline.
 *
 * Files are copied into the app's private cache (cacheDir/statements) and deleted after the
 * import or cancel. A password is used only to open the file once, in memory, and is never
 * written anywhere (not to the database, settings, logs or the file).
 */
object StatementFiles {
  const val MAX_BYTES = 25L * 1024 * 1024

  sealed class ReadResult {
    data class Ok(val kind: FileKind, val rows: List<TextRow>) : ReadResult()
    object NeedsPassword : ReadResult()
    object WrongPassword : ReadResult()
    /** Old .xls, or an Excel file locked with a password: we have no reader for these. */
    object LockedOffice : ReadResult()
    /** A PDF with no text in it (a scan or photo). */
    object NoText : ReadResult()
    object Unknown : ReadResult()
    object TooBig : ReadResult()
  }

  fun dir(ctx: Context): File = File(ctx.cacheDir, "statements").apply { mkdirs() }

  /** Copies a shared / picked file into our cache. Returns the private path. */
  fun copyIn(ctx: Context, uri: Uri): String {
    val name = displayName(ctx, uri) ?: "statement"
    val ext = name.substringAfterLast('.', "").lowercase().takeIf { it.length in 2..4 && it.all(Char::isLetterOrDigit) } ?: "bin"
    val out = File(dir(ctx), "in-${System.currentTimeMillis()}.$ext")
    ctx.contentResolver.openInputStream(uri).use { input ->
      requireNotNull(input) { "Can't open the shared file" }
      out.outputStream().use { o ->
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
          val n = input.read(buf)
          if (n < 0) break
          total += n
          if (total > MAX_BYTES) { o.close(); out.delete(); throw IllegalArgumentException("TOO_BIG") }
          o.write(buf, 0, n)
        }
      }
    }
    return out.absolutePath
  }

  private fun displayName(ctx: Context, uri: Uri): String? = try {
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
      if (c.moveToFirst()) c.getString(0) else null
    }
  } catch (_: Exception) {
    uri.lastPathSegment
  }

  /** Copies left behind when Android killed the app half way: everything older than this run of the app. */
  fun clearOld(ctx: Context) {
    val started = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())
    dir(ctx).listFiles()?.filter { it.lastModified() < started - 5_000 }?.forEach { it.delete() }
  }

  /** Deletes every copied statement file. */
  fun clear(ctx: Context) {
    dir(ctx).listFiles()?.forEach { it.delete() }
  }

  fun read(ctx: Context, path: String, password: String?): ReadResult {
    // the path can come in with a link (paishe://statement-import?path=…), so only our own copies are opened
    if (!PrivateFiles.isIn(dir(ctx), path)) return ReadResult.Unknown
    val file = File(path)
    if (!file.exists()) return ReadResult.Unknown
    if (file.length() > MAX_BYTES) return ReadResult.TooBig
    val head = file.inputStream().use { s -> ByteArray(512).let { b -> val n = s.read(b); if (n <= 0) ByteArray(0) else b.copyOf(n) } }
    return when (FileSniff.kind(head)) {
      FileKind.PDF -> readPdf(ctx, file, password)
      FileKind.XLSX -> try {
        ReadResult.Ok(FileKind.XLSX, Xlsx.read(file.readBytes()))
      } catch (e: IllegalArgumentException) {
        if (e.message == "TOO_BIG") ReadResult.TooBig else ReadResult.Unknown
      }
      FileKind.CSV -> ReadResult.Ok(FileKind.CSV, Csv.read(file.readText(Charsets.UTF_8)))
      FileKind.LOCKED_OFFICE -> ReadResult.LockedOffice
      FileKind.UNKNOWN -> ReadResult.Unknown
    }
  }

  private fun readPdf(ctx: Context, file: File, password: String?): ReadResult {
    PDFBoxResourceLoader.init(ctx.applicationContext)
    val doc = try {
      if (password.isNullOrEmpty()) PDDocument.load(file) else PDDocument.load(file, password)
    } catch (_: InvalidPasswordException) {
      return if (password.isNullOrEmpty()) ReadResult.NeedsPassword else ReadResult.WrongPassword
    }
    doc.use { d ->
      val pieces = ArrayList<PdfPiece>()
      val stripper = object : PDFTextStripper() {
        override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
          if (textPositions.isEmpty() || text.isBlank()) return
          val f = textPositions.first()
          val l = textPositions.last()
          pieces.add(PdfPiece(currentPageNo, f.xDirAdj, f.yDirAdj, l.xDirAdj + l.widthDirAdj, text))
        }
      }
      stripper.sortByPosition = true
      stripper.getText(d)
      if (pieces.isEmpty()) return ReadResult.NoText
      return ReadResult.Ok(FileKind.PDF, PdfLines.group(pieces))
    }
  }
}

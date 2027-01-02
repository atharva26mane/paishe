package expo.modules.paishenative.statement

import android.content.Context
import android.net.Uri
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.paishenative.core.AndroidSqlDb
import expo.modules.paishenative.core.Busy
import expo.modules.paishenative.core.Pipeline
import expo.modules.paishenative.core.PaisheDb
import expo.modules.paishenative.scan.LocalBackup
import expo.modules.paishenative.statement.StatementFiles.ReadResult
import expo.modules.paishenative.statement.logic.RowMatch
import expo.modules.paishenative.statement.logic.StatementRead
import expo.modules.paishenative.statement.logic.StatementReaders
import expo.modules.paishenative.statement.logic.StatementRow
import expo.modules.paishenative.statement.logic.StatementStore
import expo.modules.paishenative.statement.logic.StatementSummary
import java.time.ZoneId

/**
 * JS side of statement import (PhonePe / Google Pay). Separate from PaisheNative so the SMS
 * history scan and this feature don't edit the same file.
 */
class PaisheStatementModule : Module() {
  private val context: Context
    get() = appContext.reactContext?.applicationContext ?: throw IllegalStateException("No context")

  private fun store() = StatementStore(AndroidSqlDb(PaisheDb.get(context)))

  override fun definition() = ModuleDefinition {
    Name("PaisheStatement")

    Events("onStatementShared")

    OnCreate {
      ShareInbox.listener = { sendEvent("onStatementShared", mapOf<String, Any?>()) }
      try {
        StatementFiles.clearOld(context)
      } catch (_: Throwable) {
      }
    }

    OnDestroy {
      ShareInbox.listener = null
    }

    /** A file shared to Paishe that the import screen hasn't opened yet, or null. */
    Function("takeShared") { ShareInbox.take() }

    /** Copies a picked file (content:// or file://) into the private cache. */
    AsyncFunction("copyIn") { uri: String ->
      StatementFiles.copyIn(context, Uri.parse(uri))
    }

    /**
     * Opens the file. The password (if any) is used here once and then dropped.
     * Returns { status, kind?, lines? }.
     */
    AsyncFunction("open") { path: String, password: String? ->
      when (val r = StatementFiles.read(context, path, password)) {
        is ReadResult.Ok -> {
          val zone = ZoneId.systemDefault()
          val read = StatementReaders.read(r.rows, zone)
          if (read == null) {
            StatementSession.clear()
            mapOf("status" to "NOT_A_STATEMENT", "kind" to r.kind.name, "lines" to r.rows.size)
          } else {
            val (matches, summary) = store().preview(read, r.rows.size)
            StatementSession.read = read
            StatementSession.matches = matches
            mapOf(
              "status" to "OK",
              "kind" to r.kind.name,
              "lines" to r.rows.size,
              "summary" to summaryMap(summary),
              "issues" to read.issues.map { mapOf("page" to it.page, "line" to it.lineNo, "text" to it.text, "reason" to it.reason) },
              "possible" to matches.filterIsInstance<RowMatch.Possible>().map { rowMap(it.row) + ("matchesTxId" to it.txId.toDouble()) },
            )
          }
        }
        ReadResult.NeedsPassword -> mapOf("status" to "NEEDS_PASSWORD")
        ReadResult.WrongPassword -> mapOf("status" to "WRONG_PASSWORD")
        ReadResult.LockedOffice -> mapOf("status" to "LOCKED_OFFICE")
        ReadResult.NoText -> mapOf("status" to "NO_TEXT")
        ReadResult.TooBig -> mapOf("status" to "TOO_BIG")
        ReadResult.Unknown -> mapOf("status" to "UNKNOWN")
      }
    }

    /**
     * Saves what the preview showed. Possible duplicates go to Needs review.
     * Makes the local backup first. Never shows popups, notifications or reminders.
     */
    AsyncFunction("importNow") {
      Busy.during(Busy.IMPORT) { importNow() }
    }

    /** Removes what that import added (keeps payments edited by hand) and puts back details it filled in. */
    AsyncFunction("undo") { importId: Double ->
      Busy.during(Busy.IMPORT) {
        val r = store().undo(importId.toLong())
        Pipeline.afterChange(context, "import")
        mapOf("removed" to r.removed, "kept" to r.kept, "restored" to r.restored)
      }
    }

    /** Deletes the copied files and forgets what was read. */
    AsyncFunction("discard") {
      StatementSession.clear()
      StatementFiles.clear(context)
      true
    }
  }

  private fun importNow(): Map<String, Any?> {
    val read = StatementSession.read ?: throw IllegalStateException("Open a statement first")
    val backup = LocalBackup.make(context, 0)
    val r = store().commit(read, backup)
    StatementSession.clear()
    StatementFiles.clear(context)
    Pipeline.afterChange(context, "import")
    return mapOf(
      "importId" to r.importId.toDouble(),
      "added" to r.added,
      "filled" to r.filled,
      "already" to r.already,
      "toReview" to r.toReview,
      "backupPath" to backup,
    )
  }
}

private fun summaryMap(s: StatementSummary): Map<String, Any?> = mapOf(
  "app" to s.app.name,
  "found" to s.found,
  "fromTime" to s.fromTime?.toDouble(),
  "toTime" to s.toTime?.toDouble(),
  "newCount" to s.newCount,
  "alreadyInPaishe" to s.alreadyInPaishe,
  "possibleDuplicates" to s.possibleDuplicates,
  "failedLeftOut" to s.failedLeftOut,
  "repeatsInFile" to s.repeatsInFile,
  "notUnderstood" to s.notUnderstood,
  "spentPaise" to s.spentPaise.toDouble(),
  "earnedPaise" to s.earnedPaise.toDouble(),
  "refundsPaise" to s.refundsPaise.toDouble(),
  "detailsToFill" to s.detailsToFill,
)

private fun rowMap(r: StatementRow): Map<String, Any?> = mapOf(
  "line" to r.lineNo,
  "type" to r.type.name,
  "amountPaise" to r.amountPaise.toDouble(),
  "time" to r.time.toDouble(),
  "name" to r.name,
)

/** What was read from the open file, kept in memory only until Import or Cancel. */
object StatementSession {
  @Volatile var read: StatementRead? = null
  @Volatile var matches: List<RowMatch> = emptyList()
  fun clear() { read = null; matches = emptyList() }
}

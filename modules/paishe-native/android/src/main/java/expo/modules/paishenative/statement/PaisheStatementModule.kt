package expo.modules.paishenative.statement

import android.content.Context
import android.net.Uri
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.paishenative.statement.StatementFiles.ReadResult

/**
 * JS side of statement import (PhonePe / Google Pay). Separate from PaisheNative so the SMS
 * history scan and this feature don't edit the same file.
 */
class PaisheStatementModule : Module() {
  private val context: Context
    get() = appContext.reactContext?.applicationContext ?: throw IllegalStateException("No context")

  override fun definition() = ModuleDefinition {
    Name("PaisheStatement")

    Events("onStatementShared")

    OnCreate {
      ShareInbox.listener = { sendEvent("onStatementShared", mapOf<String, Any?>()) }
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
          StatementSession.rows = r.rows
          StatementSession.kind = r.kind
          mapOf("status" to "OK", "kind" to r.kind.name, "lines" to r.rows.size)
        }
        ReadResult.NeedsPassword -> mapOf("status" to "NEEDS_PASSWORD")
        ReadResult.WrongPassword -> mapOf("status" to "WRONG_PASSWORD")
        ReadResult.LockedOffice -> mapOf("status" to "LOCKED_OFFICE")
        ReadResult.NoText -> mapOf("status" to "NO_TEXT")
        ReadResult.TooBig -> mapOf("status" to "TOO_BIG")
        ReadResult.Unknown -> mapOf("status" to "UNKNOWN")
      }
    }

    /** Deletes the copied files and forgets what was read. */
    AsyncFunction("discard") {
      StatementSession.clear()
      StatementFiles.clear(context)
      true
    }
  }
}

/** What was read from the open file, kept in memory only until Import or Cancel. */
object StatementSession {
  @Volatile var rows: List<expo.modules.paishenative.statement.logic.TextRow> = emptyList()
  @Volatile var kind: expo.modules.paishenative.statement.logic.FileKind? = null
  fun clear() { rows = emptyList(); kind = null }
}

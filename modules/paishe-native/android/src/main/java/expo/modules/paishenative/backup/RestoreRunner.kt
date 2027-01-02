package expo.modules.paishenative.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import expo.modules.paishenative.core.AndroidSqlDb
import expo.modules.paishenative.core.Busy
import expo.modules.paishenative.core.PaisheDb
import expo.modules.paishenative.core.Pipeline
import expo.modules.paishenative.history.Restore
import expo.modules.paishenative.history.Schema
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException

/**
 * Restores a backup, always after making a copy of what is there now (files/backups, never leaves the
 * phone), so "Go back" can undo it. Runs in line with incoming alerts, so none is half saved meanwhile.
 */
object RestoreRunner {
  private const val KEEP = 2
  private val NAME = Regex("^before-restore-(\\d+)\\.db$")

  private fun dir(app: Context) = File(app.filesDir, "backups").apply { mkdirs() }

  private fun copies(app: Context): List<Pair<Long, File>> =
    (dir(app).listFiles() ?: emptyArray()).mapNotNull { f -> NAME.find(f.name)?.let { it.groupValues[1].toLong() to f } }.sortedByDescending { it.first }

  /** When the last restore was done, if going back is still possible. */
  fun lastCopyAt(context: Context): Long? = copies(context.applicationContext).firstOrNull()?.first

  fun restore(context: Context, version: Int, statements: List<Restore.Statement>) = inLine(context) { app ->
    val scratch = SQLiteDatabase.create(null)
    try {
      Restore.build(AndroidSqlDb(scratch), version, statements)
      replace(app, AndroidSqlDb(scratch))
    } finally {
      scratch.close()
    }
  }

  /** Puts back what was there before the last restore. What is there now is copied first, like any restore. */
  fun goBack(context: Context) = inLine(context) { app ->
    val file = copies(app).firstOrNull()?.second ?: throw IllegalStateException("There is no copy to go back to")
    val old = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE)
    try {
      check(old.version >= 1) { "The copy can't be read" }
      val from = AndroidSqlDb(old)
      // the app may have been updated since the copy was made
      if (old.version < Schema.VERSION) {
        from.tx { Schema.migrate(from, old.version, Schema.VERSION) }
        old.version = Schema.VERSION
      }
      replace(app, from)
    } finally {
      old.close()
    }
    file.delete()
  }

  private fun replace(app: Context, from: AndroidSqlDb) {
    val live = AndroidSqlDb(PaisheDb.get(app))
    // the newest copy is the one "Go back" opens, also if the phone's clock was set back
    val now = maxOf(System.currentTimeMillis(), (copies(app).firstOrNull()?.first ?: 0L) + 1)
    val saved = File(dir(app), "before-restore-$now.db")
    try {
      // One transaction around both: something saved (popup, app) between the copy and the restore would
      // be in neither.
      live.tx {
        copyTo(app, live, saved)
        Restore.replaceAll(from, live, now)
      }
    } catch (t: Throwable) {
      // nothing was replaced, so there is nothing to go back from
      saved.delete()
      throw t
    }
    copies(app).drop(KEEP).forEach { it.second.delete() }
  }

  private fun copyTo(app: Context, live: AndroidSqlDb, saved: File) {
    val part = File(dir(app), "before-restore.part")
    part.delete()
    try {
      val copy = SQLiteDatabase.openOrCreateDatabase(part, null)
      try {
        val to = AndroidSqlDb(copy)
        to.tx {
          Schema.migrate(to, 0, Schema.VERSION)
          Restore.copyAll(live, to)
        }
        copy.version = Schema.VERSION
      } finally {
        copy.close()
      }
      File(part.path + "-journal").delete()
      check(part.renameTo(saved)) { "rename" }
    } catch (t: Throwable) {
      part.delete()
      throw IllegalStateException("Paishe could not make a safety copy first (is the phone's storage full?)", t)
    }
  }

  /** Marked busy ("restore") from start to end, so no update is installed in the middle of it. */
  private fun inLine(context: Context, block: (Context) -> Unit) {
    Busy.begin(Busy.RESTORE)
    try {
      val app = context.applicationContext
      try {
        Pipeline.executor.submit(Callable { block(app) }).get()
      } catch (e: ExecutionException) {
        throw e.cause ?: e
      }
      try {
        Pipeline.afterChange(app, "restore")
      } catch (t: Throwable) {
        // the data is already replaced: a notification problem must not be told as "nothing was changed"
        Log.e("PaisheRestore", "restored, but could not refresh", t)
      }
    } finally {
      Busy.end(Busy.RESTORE)
    }
  }
}

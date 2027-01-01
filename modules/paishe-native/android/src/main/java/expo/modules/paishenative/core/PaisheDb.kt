package expo.modules.paishenative.core

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import expo.modules.paishenative.history.Schema
import java.io.File

/**
 * The one and only database connection for the whole app (native popup + JS screens).
 *
 * File: filesDir/SQLite/paishe.db (WAL mode).
 * Schema version lives in PRAGMA user_version. Migrations run here, natively, on first open,
 * so the popup works even if the JS app has never been opened.
 *
 * JS does NOT open its own SQLite copy: it calls dbQuery/dbRun on the native module, so there is
 * exactly one SQLite engine touching the file (two engines in one process can't lock each other).
 */
class PaisheDb private constructor(context: Context, path: String) :
  SQLiteOpenHelper(context, path, null, SCHEMA_VERSION) {

  init {
    setWriteAheadLoggingEnabled(true)
  }

  override fun onCreate(db: SQLiteDatabase) {
    Migrations.migrate(db, 0, SCHEMA_VERSION)
  }

  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    Migrations.migrate(db, oldVersion, newVersion)
  }

  companion object {
    const val SCHEMA_VERSION = Schema.VERSION
    const val FILE_NAME = "paishe.db"

    @Volatile private var helper: PaisheDb? = null

    fun path(context: Context): String {
      val dir = File(context.applicationContext.filesDir, "SQLite")
      if (!dir.exists()) dir.mkdirs()
      return File(dir, FILE_NAME).absolutePath
    }

    fun get(context: Context): SQLiteDatabase {
      val h = helper ?: synchronized(this) {
        helper ?: run {
          copyBeforeUpgrade(context.applicationContext)
          PaisheDb(context.applicationContext, path(context)).also { helper = it }
        }
      }
      return h.writableDatabase
    }

    /**
     * "Backup first": a copy of the database as the earlier version left it, before an update changes it.
     * files/backups/before-update-from-v3.db, never leaves the phone. A copy from a first try is kept.
     * If the copy can't be made (no space), the upgrade still runs: it is one transaction and only adds.
     */
    private fun copyBeforeUpgrade(app: Context) {
      val file = File(path(app))
      if (!file.exists() || file.length() == 0L) return
      try {
        val version = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
          // everything still in the -wal file goes into the main one, so copying that is enough
          if (db.version in 1 until SCHEMA_VERSION) db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
          db.version
        }
        if (version !in 1 until SCHEMA_VERSION) return
        val copy = File(File(app.filesDir, "backups").apply { mkdirs() }, "before-update-from-v$version.db")
        if (copy.exists()) return
        val part = File(copy.path + ".part")
        file.copyTo(part, overwrite = true)
        part.renameTo(copy)
      } catch (t: Throwable) {
        Log.e("PaisheDb", "copy before upgrade failed", t)
      }
    }

    /** Used by backup import: close so the file can be replaced, next get() reopens. */
    fun closeAll() {
      synchronized(this) {
        helper?.close()
        helper = null
      }
    }
  }
}

object Migrations {
  fun migrate(db: SQLiteDatabase, from: Int, to: Int) = Schema.migrate(AndroidSqlDb(db), from, to)
}

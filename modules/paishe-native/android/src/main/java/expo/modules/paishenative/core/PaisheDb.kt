package expo.modules.paishenative.core

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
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
        helper ?: PaisheDb(context.applicationContext, path(context)).also { helper = it }
      }
      return h.writableDatabase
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

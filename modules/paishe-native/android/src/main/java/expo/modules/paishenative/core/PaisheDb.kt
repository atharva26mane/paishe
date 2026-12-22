package expo.modules.paishenative.core

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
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
    const val SCHEMA_VERSION = 1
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
  fun migrate(db: SQLiteDatabase, from: Int, to: Int) {
    var v = from
    while (v < to) {
      when (v) {
        0 -> v1(db)
      }
      v++
    }
  }

  private fun v1(db: SQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS categories (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        kind TEXT NOT NULL CHECK (kind IN ('CATEGORY','SOURCE')),
        name TEXT NOT NULL COLLATE NOCASE,
        sort_order INTEGER NOT NULL DEFAULT 0,
        skip_totals INTEGER NOT NULL DEFAULT 0,
        role TEXT,
        UNIQUE (kind, name)
      )
      """.trimIndent(),
    )
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS transactions (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        type TEXT NOT NULL CHECK (type IN ('DEBIT','CREDIT','REFUND')),
        amount_paise INTEGER NOT NULL,
        merchant TEXT,
        account_last4 TEXT,
        upi_ref TEXT,
        balance_after_paise INTEGER,
        raw_text TEXT,
        source TEXT NOT NULL,
        sender TEXT,
        occurred_at INTEGER NOT NULL,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL,
        category_id INTEGER,
        need_want TEXT CHECK (need_want IS NULL OR need_want IN ('NEED','WANT')),
        note TEXT,
        status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','DONE')),
        suggested_role TEXT,
        reminded INTEGER NOT NULL DEFAULT 0
      )
      """.trimIndent(),
    )
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_tx_time ON transactions(occurred_at)")
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_tx_status ON transactions(status)")
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_tx_ref ON transactions(upi_ref)")
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS owed (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        direction TEXT NOT NULL CHECK (direction IN ('THEY_OWE','I_OWE')),
        friend TEXT NOT NULL COLLATE NOCASE,
        amount_paise INTEGER NOT NULL,
        paid_paise INTEGER NOT NULL DEFAULT 0,
        note TEXT,
        created_at INTEGER NOT NULL,
        settled_at INTEGER,
        origin_tx_id INTEGER
      )
      """.trimIndent(),
    )
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS owed_payments (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        owed_id INTEGER NOT NULL,
        tx_id INTEGER,
        amount_paise INTEGER NOT NULL,
        created_at INTEGER NOT NULL
      )
      """.trimIndent(),
    )
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS unrecognized (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        raw_text TEXT NOT NULL,
        sender TEXT,
        source TEXT NOT NULL,
        received_at INTEGER NOT NULL,
        status TEXT NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','DISMISSED','CONVERTED')),
        tx_id INTEGER
      )
      """.trimIndent(),
    )
    db.execSQL("CREATE TABLE IF NOT EXISTS seen_messages (hash TEXT PRIMARY KEY, seen_at INTEGER NOT NULL)")
    db.execSQL("CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT)")
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS reports (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        period_from TEXT,
        period_to TEXT,
        pasted_at INTEGER NOT NULL,
        raw_text TEXT,
        data_json TEXT NOT NULL
      )
      """.trimIndent(),
    )

    // Starter debit categories (plan list + "Cash withdrawal" + "Self transfer / Card bill")
    val cats = listOf(
      "Food" to null, "Groceries" to null, "Travel" to null, "PG/Rent" to null, "Bills & Recharge" to null,
      "Shopping" to null, "Health" to null, "Entertainment" to null, "Subscriptions" to null, "Education" to null,
      "Gifts" to null, "Sent to friend" to "SENT_TO_FRIEND", "Cash withdrawal" to "CASH",
      "Self transfer / Card bill" to "SELF_TRANSFER", "Other" to null,
    )
    cats.forEachIndexed { i, (name, role) ->
      db.execSQL(
        "INSERT OR IGNORE INTO categories(kind,name,sort_order,skip_totals,role) VALUES('CATEGORY',?,?,?,?)",
        arrayOf<Any?>(name, i, if (role == "SELF_TRANSFER") 1 else 0, role),
      )
    }
    val sources = listOf(
      "Salary" to "SALARY", "Refund" to "REFUND", "Friend paid back" to "FRIEND_PAID_BACK", "Cashback" to "CASHBACK",
      "Self transfer / Card bill" to "SELF_TRANSFER", "Other income" to null,
    )
    sources.forEachIndexed { i, (name, role) ->
      db.execSQL(
        "INSERT OR IGNORE INTO categories(kind,name,sort_order,skip_totals,role) VALUES('SOURCE',?,?,?,?)",
        arrayOf<Any?>(name, i, if (role == "SELF_TRANSFER") 1 else 0, role),
      )
    }
    val defaults = mapOf(
      "watched_packages" to """["com.google.android.apps.nbu.paisa.user","com.phonepe.app","com.whatsapp"]""",
      "reminder_minutes" to "30",
      "theme" to "system",
      "lock_enabled" to "0",
      "own_names" to "[]",
    )
    defaults.forEach { (k, v) -> db.execSQL("INSERT OR IGNORE INTO settings(key,value) VALUES(?,?)", arrayOf<Any?>(k, v)) }
  }
}

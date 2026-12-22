package expo.modules.paishenative.core

import android.database.Cursor
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteProgram
import expo.modules.paishenative.history.SqlDb

/** [SqlDb] on the app's one Android SQLite connection, with typed arguments. */
class AndroidSqlDb(val db: SQLiteDatabase) : SqlDb {
  private fun bind(p: SQLiteProgram, args: Array<out Any?>) {
    args.forEachIndexed { idx, a ->
      val i = idx + 1
      when (a) {
        null -> p.bindNull(i)
        is Long -> p.bindLong(i, a)
        is Int -> p.bindLong(i, a.toLong())
        is Double -> p.bindDouble(i, a)
        is Float -> p.bindDouble(i, a.toDouble())
        is Boolean -> p.bindLong(i, if (a) 1 else 0)
        else -> p.bindString(i, a.toString())
      }
    }
  }

  override fun exec(sql: String, vararg args: Any?) {
    db.compileStatement(sql).use { s ->
      bind(s, args)
      s.execute()
    }
  }

  override fun update(sql: String, vararg args: Any?): Int =
    db.compileStatement(sql).use { s ->
      bind(s, args)
      s.executeUpdateDelete()
    }

  override fun insert(sql: String, vararg args: Any?): Long =
    db.compileStatement(sql).use { s ->
      bind(s, args)
      s.executeInsert()
    }

  override fun query(sql: String, vararg args: Any?): List<Map<String, Any?>> {
    val factory = SQLiteDatabase.CursorFactory { _, driver, editTable, query ->
      bind(query, args)
      SQLiteCursor(driver, editTable, query)
    }
    return db.rawQueryWithFactory(factory, sql, null, "").use { c ->
      val out = ArrayList<Map<String, Any?>>()
      val names = c.columnNames
      while (c.moveToNext()) {
        val row = HashMap<String, Any?>(names.size)
        for (i in names.indices) {
          row[names[i]] = when (c.getType(i)) {
            Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
            Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
            Cursor.FIELD_TYPE_STRING -> c.getString(i)
            else -> null
          }
        }
        out.add(row)
      }
      out
    }
  }

  override fun <T> tx(block: () -> T): T {
    db.beginTransaction()
    try {
      val r = block()
      db.setTransactionSuccessful()
      return r
    } finally {
      db.endTransaction()
    }
  }
}

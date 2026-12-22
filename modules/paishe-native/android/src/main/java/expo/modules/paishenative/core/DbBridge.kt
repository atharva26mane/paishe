package expo.modules.paishenative.core

import android.database.Cursor
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteProgram
import android.database.sqlite.SQLiteStatement

/** Runs SQL from JS with properly typed arguments (numbers bound as numbers, not text). */
object DbBridge {
  private fun bind(p: SQLiteProgram, args: List<Any?>) {
    args.forEachIndexed { idx, a ->
      val i = idx + 1
      when (a) {
        null -> p.bindNull(i)
        is Double -> if (a % 1.0 == 0.0 && kotlin.math.abs(a) < 9.0e15) p.bindLong(i, a.toLong()) else p.bindDouble(i, a)
        is Int -> p.bindLong(i, a.toLong())
        is Long -> p.bindLong(i, a)
        is Float -> p.bindDouble(i, a.toDouble())
        is Boolean -> p.bindLong(i, if (a) 1 else 0)
        else -> p.bindString(i, a.toString())
      }
    }
  }

  fun query(db: SQLiteDatabase, sql: String, args: List<Any?>): List<Map<String, Any?>> {
    val factory = SQLiteDatabase.CursorFactory { _, driver, editTable, query ->
      bind(query, args)
      SQLiteCursor(driver, editTable, query)
    }
    return db.rawQueryWithFactory(factory, sql, null, "").use { c -> readRows(c) }
  }

  fun run(db: SQLiteDatabase, sql: String, args: List<Any?>): Map<String, Any?> {
    val st: SQLiteStatement = db.compileStatement(sql)
    st.use { s ->
      bind(s, args)
      val verb = sql.trimStart().take(7).uppercase()
      return when {
        verb.startsWith("INSERT") || verb.startsWith("REPLACE") -> mapOf("lastId" to s.executeInsert().toDouble(), "changes" to 1.0)
        verb.startsWith("UPDATE") || verb.startsWith("DELETE") -> mapOf("lastId" to null, "changes" to s.executeUpdateDelete().toDouble())
        else -> {
          s.execute()
          mapOf("lastId" to null, "changes" to 0.0)
        }
      }
    }
  }

  private fun readRows(c: Cursor): List<Map<String, Any?>> {
    val out = ArrayList<Map<String, Any?>>()
    val names = c.columnNames
    while (c.moveToNext()) {
      val row = HashMap<String, Any?>(names.size)
      for (i in names.indices) {
        row[names[i]] = when (c.getType(i)) {
          Cursor.FIELD_TYPE_NULL -> null
          Cursor.FIELD_TYPE_INTEGER -> c.getLong(i).toDouble()
          Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
          Cursor.FIELD_TYPE_STRING -> c.getString(i)
          else -> null
        }
      }
      out.add(row)
    }
    return out
  }
}

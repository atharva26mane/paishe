package expo.modules.paishenative.history

/**
 * Tiny SQL interface so the history scan / import / undo logic has no Android imports.
 * The app uses [expo.modules.paishenative.core.AndroidSqlDb]; JVM tests use a sqlite-jdbc version.
 * Rows come back with INTEGER as Long, REAL as Double, TEXT as String.
 */
interface SqlDb {
  fun exec(sql: String, vararg args: Any?)

  /** UPDATE / DELETE: number of rows changed. */
  fun update(sql: String, vararg args: Any?): Int

  /** INSERT: the new row id. */
  fun insert(sql: String, vararg args: Any?): Long

  fun query(sql: String, vararg args: Any?): List<Map<String, Any?>>

  /** Runs [block] in one transaction: all or nothing. Nested calls join the outer transaction. */
  fun <T> tx(block: () -> T): T
}

fun SqlDb.one(sql: String, vararg args: Any?): Map<String, Any?>? = query(sql, *args).firstOrNull()

fun SqlDb.long(sql: String, vararg args: Any?): Long? = one(sql, *args)?.values?.firstOrNull()?.let { (it as Number).toLong() }

fun Map<String, Any?>.l(k: String): Long? = (this[k] as Number?)?.toLong()

fun Map<String, Any?>.s(k: String): String? = this[k] as String?

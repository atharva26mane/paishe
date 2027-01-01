package expo.modules.paishenative.history

import expo.modules.paishenative.ledger.Ledger

/**
 * Backup restore, pure Kotlin on [SqlDb].
 *
 * A backup is first put into an empty scratch database of the version it was made with, and brought up
 * to date by the same [Schema] steps an app update runs. So an old backup gets its alerts, joins and
 * questions exactly as an updated phone would, and a damaged file fails here, before any saved data is
 * touched. Only then the result replaces what is in Paishe, in one transaction.
 */
object Restore {
  data class Statement(val sql: String, val args: List<Any?>)

  /** Not carried over: an unfinished scan's working rows, and a list only versions before 4 used. */
  private val LEFT_OUT = setOf("import_staging", "seen_messages")

  /** Fills [scratch] (a new, empty database) from a backup made by schema [version]. */
  fun build(scratch: SqlDb, version: Int, statements: List<Statement>) {
    require(version in 1..Schema.VERSION) { "This backup is from a newer Paishe. Update the app first." }
    scratch.tx {
      Schema.migrate(scratch, 0, version)
      for (s in statements) scratch.exec(s.sql, *s.args.toTypedArray())
      Schema.migrate(scratch, version, Schema.VERSION)
      check((scratch.long("SELECT COUNT(*) FROM categories") ?: 0) > 0) { "This backup has no categories in it." }
    }
  }

  /** Replaces everything in [to] with what is in [from]. All or nothing. */
  fun replaceAll(from: SqlDb, to: SqlDb, now: Long): Unit = to.tx {
    // a source without a table would empty that table here, and nobody would notice
    val missing = tables(to) - tables(from).toSet()
    check(missing.isEmpty()) { "Parts of the copy are missing (${missing.joinToString()})." }
    check((from.long("SELECT COUNT(*) FROM categories") ?: 0) > 0) { "The copy is empty." }
    val locked = to.one("SELECT value FROM settings WHERE key='lock_enabled'")?.s("value") == "1"
    copyAll(from, to)
    // what an unfinished scan had found is not in a backup, so that scan can't go on
    to.exec("UPDATE imports SET status='CANCELLED', finished_at=? WHERE status IN ('SCANNING','READY')", now)
    // a backup file must not be a way to switch the fingerprint lock off
    if (locked) to.exec("INSERT OR REPLACE INTO settings(key,value) VALUES('lock_enabled','1')")
    // an AI reply to a copy made before this moment may be about other payments
    to.exec("INSERT OR REPLACE INTO settings(key,value) VALUES('restored_at',?)", now.toString())
    Ledger(to).recompute()
  }

  /**
   * Every row of every table, row numbers included (join history refers to them). Numbers already used in
   * [to] are never handed out again, so a new payment can't get the number of one that is gone.
   */
  fun copyAll(from: SqlDb, to: SqlDb): Unit = to.tx {
    val used = sequences(to)
    for (t in tables(to)) to.exec("DELETE FROM $t")
    for (t in tables(from) - LEFT_OUT) {
      // a table without its own number column still has a hidden row number
      val hidden = from.query("PRAGMA table_info($t)").none { it.s("name") == "id" && it.s("type") == "INTEGER" }
      for (r in from.query(if (hidden) "SELECT rowid AS rowid, * FROM $t" else "SELECT * FROM $t")) {
        val cols = r.keys.toList()
        to.exec("INSERT INTO $t(${cols.joinToString(",")}) VALUES(${cols.joinToString(",") { "?" }})", *cols.map { r[it] }.toTypedArray())
      }
    }
    for ((name, seq) in sequences(from)) used[name] = maxOf(seq, used[name] ?: 0)
    for ((name, seq) in used) {
      if (to.update("UPDATE sqlite_sequence SET seq=? WHERE name=?", seq, name) == 0) {
        to.exec("INSERT INTO sqlite_sequence(name,seq) VALUES(?,?)", name, seq)
      }
    }
  }

  private fun tables(db: SqlDb): List<String> =
    db.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite~_%' ESCAPE '~' AND name<>'android_metadata' ORDER BY name")
      .map { it.s("name")!! }

  private fun sequences(db: SqlDb): MutableMap<String, Long> =
    db.query("SELECT name, seq FROM sqlite_sequence").associateTo(HashMap()) { it.s("name")!! to (it.l("seq") ?: 0) }
}

package expo.modules.paishenative.statement

import android.database.sqlite.SQLiteDatabase
import expo.modules.paishenative.logic.TxType
import expo.modules.paishenative.statement.logic.KnownTx
import expo.modules.paishenative.statement.logic.RowMatch
import expo.modules.paishenative.statement.logic.StatementMatch
import expo.modules.paishenative.statement.logic.StatementRead
import expo.modules.paishenative.statement.logic.StatementSummaries
import expo.modules.paishenative.statement.logic.StatementSummary
import java.time.ZoneId

/** Builds the preview: read rows, match them against what Paishe already has. Writes nothing. */
object StatementPreview {
  fun known(db: SQLiteDatabase, fromTime: Long, toTime: Long, refs: Collection<String>): List<KnownTx> {
    val out = ArrayList<KnownTx>()
    // Payments near the file's dates (for amount + time), plus any with a ref from the file (refs match at any date).
    val day = 24 * 60 * 60 * 1000L
    val refList = refs.filter { it.isNotBlank() }.distinct()
    val refSql = if (refList.isEmpty()) "" else " OR upi_ref IN (${refList.joinToString(",") { "?" }})"
    val args = arrayOf((fromTime - day).toString(), (toTime + day).toString()) + refList.toTypedArray()
    db.rawQuery(
      "SELECT id,type,amount_paise,occurred_at,upi_ref,merchant,account_last4 FROM transactions " +
        "WHERE (occurred_at BETWEEN ? AND ?)$refSql",
      args,
    ).use { c ->
      while (c.moveToNext()) {
        out.add(
          KnownTx(
            id = c.getLong(0),
            type = TxType.valueOf(c.getString(1)),
            amountPaise = c.getLong(2),
            time = c.getLong(3),
            upiRef = c.getString(4),
            txnId = null, // stored once the shared import schema lands
            merchant = c.getString(5),
            accountLast4 = c.getString(6),
          ),
        )
      }
    }
    return out
  }

  fun build(db: SQLiteDatabase, read: StatementRead, lines: Int, zone: ZoneId): Pair<List<RowMatch>, StatementSummary> {
    val times = read.rows.map { it.time }
    val known = if (times.isEmpty()) emptyList() else known(db, times.min(), times.max(), read.rows.mapNotNull { it.utr })
    val dayOf = { t: Long -> java.time.Instant.ofEpochMilli(t).atZone(zone).toLocalDate().toEpochDay() }
    val matches = StatementMatch.matchAll(read.rows, known, dayOf)
    return matches to StatementSummaries.of(read, matches, lines)
  }
}

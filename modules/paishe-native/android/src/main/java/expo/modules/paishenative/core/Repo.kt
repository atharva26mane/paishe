package expo.modules.paishenative.core

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import expo.modules.paishenative.ledger.Answer
import expo.modules.paishenative.ledger.Ledger
import expo.modules.paishenative.ledger.Split
import expo.modules.paishenative.logic.TxType
import org.json.JSONArray
import org.json.JSONObject

data class Cat(val id: Long, val kind: String, val name: String, val role: String?, val skipTotals: Boolean)

data class TxRow(
  val id: Long,
  val type: TxType,
  val amountPaise: Long,
  val merchant: String?,
  val accountLast4: String?,
  val upiRef: String?,
  val source: String,
  val sender: String?,
  val occurredAt: Long,
  val categoryId: Long?,
  val needWant: String?,
  val note: String?,
  val status: String,
  val suggestedRole: String?,
  val deleted: Boolean = false,
  val mergedInto: Long? = null,
  /** Not counted until he answers a question about it. */
  val held: Boolean = false,
  val updatedAt: Long = 0,
  val createdAt: Long = 0,
) {
  /** Still on his lists: not deleted and not joined into another payment. */
  val live get() = !deleted && mergedInto == null
}

data class FriendDue(val friend: String, val duePaise: Long)

/** "Same payment?": [newId] might be any one of [candidates] (the closest in time first). */
data class Question(val newId: Long, val candidates: List<Long>)

/** The edit screen's and popup's answer as the app sends it. */
fun answerFromJson(j: JSONObject): Answer {
  fun text(key: String): String? = if (!j.has(key) || j.isNull(key)) null else j.getString(key)
  val splits = mutableListOf<Split>()
  val arr = j.optJSONArray("splits") ?: JSONArray()
  for (i in 0 until arr.length()) {
    val s = arr.getJSONObject(i)
    val name = s.optString("friend").trim()
    val amt = s.optLong("amountPaise", 0)
    if (name.isNotEmpty() && amt > 0) splits.add(Split(name, amt))
  }
  return Answer(
    type = TxType.valueOf(j.getString("type")),
    amountPaise = j.getLong("amountPaise"),
    categoryId = if (j.isNull("categoryId") || !j.has("categoryId")) null else j.getLong("categoryId"),
    needWant = text("needWant"),
    note = text("note")?.trim()?.ifEmpty { null },
    splits = splits,
    settleFriend = text("settleFriend")?.trim()?.ifEmpty { null },
    merchant = text("merchant")?.trim()?.ifEmpty { null },
    occurredAt = if (j.has("occurredAt") && !j.isNull("occurredAt")) j.getLong("occurredAt") else null,
    updateDetails = j.optBoolean("updateDetails", false),
  )
}

class Repo(context: Context) {
  val db: SQLiteDatabase = PaisheDb.get(context)
  val ledger = Ledger(AndroidSqlDb(db))

  // ---------- settings ----------
  fun setting(key: String): String? =
    db.rawQuery("SELECT value FROM settings WHERE key=?", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }

  fun setSetting(key: String, value: String?) {
    db.execSQL("INSERT OR REPLACE INTO settings(key,value) VALUES(?,?)", arrayOf<Any?>(key, value))
  }

  fun jsonList(key: String): List<String> = try {
    val a = JSONArray(setting(key) ?: "[]")
    (0 until a.length()).map { a.getString(it) }
  } catch (e: Exception) {
    emptyList()
  }

  fun ownNames() = jsonList("own_names")
  fun watchedPackages() = jsonList("watched_packages").toSet()
  fun reminderMinutes(): Int = setting("reminder_minutes")?.toIntOrNull() ?: 30
  fun theme(): String = setting("theme") ?: "system"

  // ---------- transactions ----------
  fun getTx(id: Long): TxRow? =
    db.rawQuery(
      "SELECT id,type,amount_paise,merchant,account_last4,upi_ref,source,sender,occurred_at,category_id,need_want,note,status,suggested_role," +
        "deleted_at,merged_into,held,updated_at,created_at FROM transactions WHERE id=?",
      arrayOf(id.toString()),
    ).use { c ->
      if (!c.moveToFirst()) null else TxRow(
        id = c.getLong(0), type = TxType.valueOf(c.getString(1)), amountPaise = c.getLong(2), merchant = c.getStringOrNull(3),
        accountLast4 = c.getStringOrNull(4), upiRef = c.getStringOrNull(5), source = c.getString(6), sender = c.getStringOrNull(7),
        occurredAt = c.getLong(8), categoryId = c.getLongOrNull(9), needWant = c.getStringOrNull(10), note = c.getStringOrNull(11),
        status = c.getString(12), suggestedRole = c.getStringOrNull(13),
        deleted = !c.isNull(14), mergedInto = c.getLongOrNull(15), held = c.getInt(16) == 1, updatedAt = c.getLong(17),
        createdAt = c.getLong(18),
      )
    }

  /** What friends owe for this payment: name to paise. */
  fun splitsOf(txId: Long): List<Pair<String, Long>> =
    db.rawQuery("SELECT friend, amount_paise FROM owed WHERE origin_tx_id=? AND direction='THEY_OWE' ORDER BY id", arrayOf(txId.toString())).use { c ->
      val out = mutableListOf<Pair<String, Long>>()
      while (c.moveToNext()) out.add(c.getString(0) to c.getLong(1))
      out
    }

  /** Who told Paishe about this payment: (source, sender), first alert first. */
  fun alertSenders(txId: Long): List<Pair<String, String?>> =
    db.rawQuery("SELECT source, sender FROM evidence WHERE tx_id=? ORDER BY id", arrayOf(txId.toString())).use { c ->
      val out = LinkedHashSet<Pair<String, String?>>()
      while (c.moveToNext()) out.add(c.getString(0) to c.getStringOrNull(1))
      out.toList()
    }

  /** Saved payments [txId] might be, still waiting for his answer. */
  fun openCandidates(txId: Long): List<Long> = ids(
    "SELECT a.id FROM pairs p JOIN transactions a ON a.id=p.tx_a JOIN transactions b ON b.id=p.tx_b " +
      "WHERE p.tx_b=? AND p.status='OPEN' AND a.merged_into IS NULL AND b.merged_into IS NULL ORDER BY ABS(a.occurred_at-b.occurred_at), a.id",
    txId,
  )

  /** Open "Same payment?" questions this payment is part of, on either side. */
  fun questionsFor(txId: Long): List<Question> {
    val newer = ids("SELECT p.tx_b FROM pairs p JOIN transactions b ON b.id=p.tx_b WHERE p.tx_a=? AND p.status='OPEN' AND b.merged_into IS NULL ORDER BY p.tx_b", txId)
    return (listOf(txId) + newer).map { Question(it, openCandidates(it)) }.filter { it.candidates.isNotEmpty() }
  }

  private fun ids(sql: String, id: Long): List<Long> = db.rawQuery(sql, arrayOf(id.toString())).use { c ->
    val out = mutableListOf<Long>()
    while (c.moveToNext()) out.add(c.getLong(0))
    out
  }

  fun categories(kind: String): List<Cat> =
    db.rawQuery("SELECT id,kind,name,role,skip_totals FROM categories WHERE kind=? ORDER BY sort_order, id", arrayOf(kind)).use { c ->
      val out = mutableListOf<Cat>()
      while (c.moveToNext()) out.add(Cat(c.getLong(0), c.getString(1), c.getString(2), c.getStringOrNull(3), c.getInt(4) == 1))
      out
    }

  fun category(id: Long?): Cat? = if (id == null) null else
    db.rawQuery("SELECT id,kind,name,role,skip_totals FROM categories WHERE id=?", arrayOf(id.toString())).use { c ->
      if (c.moveToFirst()) Cat(c.getLong(0), c.getString(1), c.getString(2), c.getStringOrNull(3), c.getInt(4) == 1) else null
    }

  fun categoryByRole(kind: String, role: String): Cat? = categories(kind).firstOrNull { it.role == role }

  // ---------- money owed ----------
  fun openDues(direction: String): List<FriendDue> =
    db.rawQuery(
      "SELECT friend, SUM(amount_paise - paid_paise) FROM owed WHERE direction=? AND settled_at IS NULL AND " +
        "(origin_tx_id IS NULL OR origin_tx_id NOT IN (SELECT id FROM transactions WHERE held=1)) " +
        "GROUP BY friend COLLATE NOCASE HAVING SUM(amount_paise - paid_paise) > 0 ORDER BY MIN(created_at)",
      arrayOf(direction),
    ).use { c ->
      val out = mutableListOf<FriendDue>()
      while (c.moveToNext()) out.add(FriendDue(c.getString(0), c.getLong(1)))
      out
    }

  fun recentFriendNames(limit: Int = 12): List<String> =
    db.rawQuery("SELECT friend FROM owed GROUP BY friend COLLATE NOCASE ORDER BY MAX(created_at) DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
      val out = mutableListOf<String>()
      while (c.moveToNext()) out.add(c.getString(0))
      out
    }

  // ---------- pending / reminders ----------
  fun pendingCount(): Int =
    db.rawQuery("SELECT COUNT(*) FROM payments WHERE status='PENDING' AND held=0", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

  /** created_at of the oldest pending transaction that hasn't been reminded yet. */
  fun oldestUnremindedPending(): Long? =
    db.rawQuery("SELECT MIN(created_at) FROM payments WHERE status='PENDING' AND reminded=0 AND held=0", null).use {
      if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
    }

  fun dueForReminder(cutoff: Long): Int =
    db.rawQuery("SELECT COUNT(*) FROM payments WHERE status='PENDING' AND reminded=0 AND held=0 AND created_at<=?", arrayOf(cutoff.toString())).use {
      if (it.moveToFirst()) it.getInt(0) else 0
    }

  fun markRemindedUpTo(cutoff: Long): Int {
    val v = ContentValues().apply { put("reminded", 1) }
    return db.update("transactions", v, "status='PENDING' AND reminded=0 AND held=0 AND deleted_at IS NULL AND merged_into IS NULL AND created_at<=?", arrayOf(cutoff.toString()))
  }
}

fun Cursor.getStringOrNull(i: Int): String? = if (isNull(i)) null else getString(i)
fun Cursor.getLongOrNull(i: Int): Long? = if (isNull(i)) null else getLong(i)

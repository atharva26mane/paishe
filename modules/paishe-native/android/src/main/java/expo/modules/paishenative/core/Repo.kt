package expo.modules.paishenative.core

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import expo.modules.paishenative.history.HistoryStore
import expo.modules.paishenative.logic.Banks
import expo.modules.paishenative.logic.ExistingTx
import expo.modules.paishenative.logic.Formats
import expo.modules.paishenative.logic.Names
import expo.modules.paishenative.logic.ParsedTx
import expo.modules.paishenative.logic.Roles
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
)

data class FriendDue(val friend: String, val duePaise: Long)

data class Split(val friend: String, val amountPaise: Long)

/** What the user answered in the popup (or the edit screen). */
data class Answer(
  val type: TxType,
  val amountPaise: Long,
  val categoryId: Long?,
  val needWant: String?,
  val note: String?,
  val splits: List<Split>,
  /** For "Friend paid back" (credit) or "Sent to friend" paying back (debit): friend to settle. */
  val settleFriend: String?,
  val merchant: String? = null,
  val occurredAt: Long? = null,
  /** True when caller wants merchant/occurredAt updated (edit screen). */
  val updateDetails: Boolean = false,
) {
  companion object {
    fun fromJson(j: JSONObject): Answer {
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
        needWant = j.optStringOrNull("needWant"),
        note = j.optStringOrNull("note")?.trim()?.ifEmpty { null },
        splits = splits,
        settleFriend = j.optStringOrNull("settleFriend")?.trim()?.ifEmpty { null },
        merchant = j.optStringOrNull("merchant")?.trim()?.ifEmpty { null },
        occurredAt = if (j.has("occurredAt") && !j.isNull("occurredAt")) j.getLong("occurredAt") else null,
        updateDetails = j.optBoolean("updateDetails", false),
      )
    }

    private fun JSONObject.optStringOrNull(key: String): String? = if (!has(key) || isNull(key)) null else getString(key)
  }
}

class Repo(context: Context) {
  val db: SQLiteDatabase = PaisheDb.get(context)
  val history = HistoryStore(AndroidSqlDb(db))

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

  // ---------- seen messages ----------
  fun isSeen(hash: String, now: Long): Boolean =
    db.rawQuery("SELECT seen_at FROM seen_messages WHERE hash=?", arrayOf(hash)).use {
      it.moveToFirst() && now - it.getLong(0) < 24 * 3600_000L
    }

  fun markSeen(hash: String, now: Long) {
    db.execSQL("INSERT OR REPLACE INTO seen_messages(hash,seen_at) VALUES(?,?)", arrayOf<Any?>(hash, now))
    db.execSQL("DELETE FROM seen_messages WHERE seen_at < ?", arrayOf<Any?>(now - 3 * 24 * 3600_000L))
  }

  // ---------- transactions ----------
  fun dedupeCandidates(p: ParsedTx): List<ExistingTx> {
    val out = mutableListOf<ExistingTx>()
    val sql = "SELECT id,type,amount_paise,occurred_at,upi_ref,source FROM transactions WHERE " +
      "(type=? AND occurred_at BETWEEN ? AND ?) OR (upi_ref IS NOT NULL AND upi_ref=?) ORDER BY id DESC LIMIT 50"
    db.rawQuery(
      sql,
      arrayOf(p.type.name, (p.time - 10 * 60_000).toString(), (p.time + 10 * 60_000).toString(), p.upiRef ?: "\u0000none"),
    ).use { c ->
      while (c.moveToNext()) {
        out.add(ExistingTx(c.getLong(0), TxType.valueOf(c.getString(1)), c.getLong(2), c.getLong(3), c.getStringOrNull(4), c.getString(5)))
      }
    }
    return out
  }

  fun insertParsed(p: ParsedTx, suggestedRole: String?, now: Long): Long {
    val extra = history.liveExtras(p)
    val v = ContentValues().apply {
      put("name_key", extra.nameKey)
      put("bank", extra.bank)
      // "category once per name" rule: the popup opens with it already picked
      if (extra.categoryId != null) {
        put("category_id", extra.categoryId)
        put("category_by", "RULE")
      }
      put("type", p.type.name)
      put("amount_paise", p.amountPaise)
      put("merchant", p.merchantOrPerson)
      put("account_last4", p.accountLast4)
      put("upi_ref", p.upiRef)
      if (p.balanceAfterPaise != null) put("balance_after_paise", p.balanceAfterPaise) else putNull("balance_after_paise")
      put("raw_text", p.rawText)
      put("source", p.source)
      put("sender", p.sender)
      put("occurred_at", p.time)
      put("created_at", now)
      put("updated_at", now)
      put("status", "PENDING")
      put("suggested_role", suggestedRole)
    }
    return db.insertOrThrow("transactions", null, v)
  }

  /** Same payment seen again from another source: fill missing info, keep one row. */
  fun mergeInto(id: Long, p: ParsedTx, now: Long) {
    val t = getTx(id) ?: return
    val raw = db.rawQuery("SELECT raw_text FROM transactions WHERE id=?", arrayOf(id.toString())).use { if (it.moveToFirst()) it.getStringOrNull(0) else null }
    val v = ContentValues()
    if (t.merchant.isNullOrBlank() && !p.merchantOrPerson.isNullOrBlank()) v.put("merchant", p.merchantOrPerson)
    // A real name from the UPI app is nicer than a bare VPA from the bank SMS
    if (t.merchant != null && t.merchant.contains('@') && p.merchantOrPerson != null && !p.merchantOrPerson.contains('@')) v.put("merchant", p.merchantOrPerson)
    if (t.accountLast4 == null && p.accountLast4 != null) v.put("account_last4", p.accountLast4)
    if (t.upiRef == null && p.upiRef != null) v.put("upi_ref", p.upiRef)
    if (p.balanceAfterPaise != null) v.put("balance_after_paise", p.balanceAfterPaise)
    if (t.suggestedRole == null && p.suggestedRole != null) v.put("suggested_role", p.suggestedRole)
    v.put("raw_text", listOfNotNull(raw, "[${p.source}] ${p.rawText}").joinToString("\n---\n"))
    v.put("updated_at", now)
    db.update("transactions", v, "id=?", arrayOf(id.toString()))
  }

  fun getTx(id: Long): TxRow? =
    db.rawQuery(
      "SELECT id,type,amount_paise,merchant,account_last4,upi_ref,source,sender,occurred_at,category_id,need_want,note,status,suggested_role FROM transactions WHERE id=?",
      arrayOf(id.toString()),
    ).use { c ->
      if (!c.moveToFirst()) null else TxRow(
        id = c.getLong(0), type = TxType.valueOf(c.getString(1)), amountPaise = c.getLong(2), merchant = c.getStringOrNull(3),
        accountLast4 = c.getStringOrNull(4), upiRef = c.getStringOrNull(5), source = c.getString(6), sender = c.getStringOrNull(7),
        occurredAt = c.getLong(8), categoryId = c.getLongOrNull(9), needWant = c.getStringOrNull(10), note = c.getStringOrNull(11),
        status = c.getString(12), suggestedRole = c.getStringOrNull(13),
      )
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

  fun isComplete(type: TxType, categoryId: Long?, needWant: String?): Boolean {
    val cat = category(categoryId) ?: return false
    return when (type) {
      TxType.DEBIT -> cat.kind == "CATEGORY" && (needWant != null || cat.skipTotals)
      else -> cat.kind == "SOURCE"
    }
  }

  // ---------- money owed ----------
  fun openDues(direction: String): List<FriendDue> =
    db.rawQuery(
      "SELECT friend, SUM(amount_paise - paid_paise) FROM owed WHERE direction=? AND settled_at IS NULL GROUP BY friend COLLATE NOCASE HAVING SUM(amount_paise - paid_paise) > 0 ORDER BY MIN(created_at)",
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

  private fun undoSettlementsBy(txId: Long) {
    db.rawQuery("SELECT owed_id, amount_paise FROM owed_payments WHERE tx_id=?", arrayOf(txId.toString())).use { c ->
      while (c.moveToNext()) {
        db.execSQL(
          "UPDATE owed SET paid_paise = MAX(0, paid_paise - ?), settled_at = NULL WHERE id=?",
          arrayOf<Any?>(c.getLong(1), c.getLong(0)),
        )
      }
    }
    db.execSQL("DELETE FROM owed_payments WHERE tx_id=?", arrayOf<Any?>(txId))
  }

  /** Apply [amount] to the friend's open rows, oldest first. Returns how much was applied. */
  fun settle(direction: String, friend: String, amount: Long, txId: Long?, now: Long): Long {
    var left = amount
    val rows = mutableListOf<Triple<Long, Long, Long>>()
    db.rawQuery(
      "SELECT id, amount_paise, paid_paise FROM owed WHERE direction=? AND friend=? COLLATE NOCASE AND settled_at IS NULL ORDER BY created_at, id",
      arrayOf(direction, friend),
    ).use { c -> while (c.moveToNext()) rows.add(Triple(c.getLong(0), c.getLong(1), c.getLong(2))) }
    for ((id, amt, paid) in rows) {
      if (left <= 0) break
      val due = amt - paid
      if (due <= 0) continue
      val pay = minOf(due, left)
      left -= pay
      val newPaid = paid + pay
      db.execSQL(
        "UPDATE owed SET paid_paise=?, settled_at=? WHERE id=?",
        arrayOf<Any?>(newPaid, if (newPaid >= amt) now else null, id),
      )
      db.execSQL("INSERT INTO owed_payments(owed_id,tx_id,amount_paise,created_at) VALUES(?,?,?,?)", arrayOf<Any?>(id, txId, pay, now))
    }
    return amount - left
  }

  /** Save the user's answer. Re-saving the same transaction is safe (splits/settlements are redone). */
  fun saveAnswer(id: Long, a: Answer, now: Long) {
    db.beginTransaction()
    try {
      val cat = category(a.categoryId)
      val complete = isComplete(a.type, a.categoryId, a.needWant)
      val oldStatus = db.rawQuery("SELECT status FROM transactions WHERE id=?", arrayOf(id.toString())).use {
        if (it.moveToFirst()) it.getString(0) else "PENDING"
      }
      val v = ContentValues().apply {
        put("type", a.type.name)
        put("amount_paise", a.amountPaise)
        if (a.categoryId != null) put("category_id", a.categoryId) else putNull("category_id")
        if (a.type == TxType.DEBIT && a.needWant != null) put("need_want", a.needWant) else putNull("need_want")
        if (a.note != null) put("note", a.note) else putNull("note")
        // Imported (old SMS) payments never move into Pending: they stay Imported until complete.
        put("status", if (complete) "DONE" else if (oldStatus == "IMPORTED") "IMPORTED" else "PENDING")
        put("updated_at", now)
        put("user_edited", 1)
        if (a.categoryId != null) put("category_by", "HAND") else putNull("category_by")
        if (a.updateDetails) {
          put("name_key", Names.key(Names.clean(a.merchant) ?: a.merchant))
          if (a.merchant != null) put("merchant", a.merchant) else putNull("merchant")
          if (a.occurredAt != null) put("occurred_at", a.occurredAt)
        }
      }
      db.update("transactions", v, "id=?", arrayOf(id.toString()))

      // Splits: friends owe me (only for debits). Rows that already got payments are kept.
      undoSettlementsBy(id)
      db.execSQL("DELETE FROM owed WHERE origin_tx_id=? AND paid_paise=0", arrayOf<Any?>(id))
      val kept = mutableSetOf<String>()
      db.rawQuery("SELECT friend FROM owed WHERE origin_tx_id=?", arrayOf(id.toString())).use { c ->
        while (c.moveToNext()) kept.add(c.getString(0).lowercase())
      }
      if (a.type == TxType.DEBIT) {
        for (s in a.splits) {
          if (s.friend.lowercase() in kept) continue
          db.execSQL(
            "INSERT INTO owed(direction,friend,amount_paise,paid_paise,note,created_at,origin_tx_id) VALUES('THEY_OWE',?,?,0,?,?,?)",
            arrayOf<Any?>(s.friend, s.amountPaise, a.note, now, id),
          )
        }
      }

      // Settlements
      if (a.settleFriend != null && cat != null) {
        if (a.type != TxType.DEBIT && cat.role == Roles.FRIEND_PAID_BACK) {
          settle("THEY_OWE", a.settleFriend, a.amountPaise, id, now)
        } else if (a.type == TxType.DEBIT && cat.role == Roles.SENT_TO_FRIEND) {
          settle("I_OWE", a.settleFriend, a.amountPaise, id, now)
        }
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
  }

  fun deleteTx(id: Long) {
    db.beginTransaction()
    try {
      undoSettlementsBy(id)
      db.execSQL("DELETE FROM owed WHERE origin_tx_id=? AND paid_paise=0", arrayOf<Any?>(id))
      db.execSQL("UPDATE owed SET origin_tx_id=NULL WHERE origin_tx_id=?", arrayOf<Any?>(id))
      db.execSQL("UPDATE unrecognized SET tx_id=NULL WHERE tx_id=?", arrayOf<Any?>(id))
      db.execSQL("DELETE FROM transactions WHERE id=?", arrayOf<Any?>(id))
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
  }

  fun insertManual(type: TxType, amountPaise: Long, merchant: String?, occurredAt: Long, now: Long): Long {
    val v = ContentValues().apply {
      put("type", type.name)
      put("amount_paise", amountPaise)
      put("merchant", merchant)
      put("source", "MANUAL")
      put("sender", "Cash/manual")
      put("bank", "Cash")
      put("name_key", Names.key(Names.clean(merchant) ?: merchant))
      put("occurred_at", occurredAt)
      put("created_at", now)
      put("updated_at", now)
      put("status", "PENDING")
      put("reminded", 1)
    }
    return db.insertOrThrow("transactions", null, v)
  }

  // ---------- unrecognized ----------
  fun insertUnrecognized(text: String, sender: String?, source: String, time: Long): Long {
    val v = ContentValues().apply {
      put("raw_text", text)
      put("sender", sender)
      put("source", source)
      put("received_at", time)
      put("status", "OPEN")
      val bank = Banks.fromSender(source, sender)
      put("bank", bank)
      put("format_key", Formats.key(bank, text))
    }
    return db.insertOrThrow("unrecognized", null, v)
  }

  /** Turn an Unrecognized message into a Pending payment (keeps its original text, sender and time). */
  fun convertUnrecognized(id: Long, type: TxType, amountPaise: Long, merchant: String?, now: Long): Long? {
    var text: String? = null
    var sender: String? = null
    var source = "SMS"
    var time = now
    var importId: Long? = null
    var smsKey: String? = null
    db.rawQuery("SELECT raw_text, sender, source, received_at, import_id, sms_key FROM unrecognized WHERE id=?", arrayOf(id.toString())).use { c ->
      if (!c.moveToFirst()) return null
      text = c.getString(0)
      sender = c.getStringOrNull(1)
      source = c.getString(2)
      time = c.getLong(3)
      importId = c.getLongOrNull(4)
      smsKey = c.getStringOrNull(5)
    }
    db.beginTransaction()
    try {
      val v = ContentValues().apply {
        put("type", type.name)
        put("amount_paise", amountPaise)
        put("merchant", merchant)
        put("raw_text", text)
        put("source", source)
        put("sender", sender)
        put("occurred_at", time)
        put("created_at", now)
        put("updated_at", now)
        // from an old-SMS import: Imported, no popup; otherwise Pending + popup as before
        put("status", if (importId != null) "IMPORTED" else "PENDING")
        put("reminded", 1)
        put("bank", Banks.fromSender(source, sender))
        put("name_key", Names.key(Names.clean(merchant) ?: merchant))
        put("merchant_raw", merchant)
        if (importId != null) put("import_id", importId)
        if (smsKey != null) put("sms_key", smsKey)
      }
      val txId = db.insertOrThrow("transactions", null, v)
      db.execSQL("UPDATE unrecognized SET status='CONVERTED', tx_id=? WHERE id=?", arrayOf<Any?>(txId, id))
      db.execSQL("UPDATE scanned_sms SET kind='TX', tx_id=? WHERE unrec_id=?", arrayOf<Any?>(txId, id))
      db.setTransactionSuccessful()
      return txId
    } finally {
      db.endTransaction()
    }
  }

  // ---------- pending / reminders ----------
  fun pendingCount(): Int =
    db.rawQuery("SELECT COUNT(*) FROM transactions WHERE status='PENDING'", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

  /** created_at of the oldest pending transaction that hasn't been reminded yet. */
  fun oldestUnremindedPending(): Long? =
    db.rawQuery("SELECT MIN(created_at) FROM transactions WHERE status='PENDING' AND reminded=0", null).use {
      if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
    }

  fun markRemindedUpTo(cutoff: Long): Int {
    val v = ContentValues().apply { put("reminded", 1) }
    return db.update("transactions", v, "status='PENDING' AND reminded=0 AND created_at<=?", arrayOf(cutoff.toString()))
  }
}

fun Cursor.getStringOrNull(i: Int): String? = if (isNull(i)) null else getString(i)
fun Cursor.getLongOrNull(i: Int): Long? = if (isNull(i)) null else getLong(i)

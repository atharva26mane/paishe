package expo.modules.paishenative.ledger

import expo.modules.paishenative.history.JdbcSqlDb
import expo.modules.paishenative.history.SqlDb
import expo.modules.paishenative.history.l
import expo.modules.paishenative.history.long
import expo.modules.paishenative.history.one
import expo.modules.paishenative.history.s
import expo.modules.paishenative.logic.Sources
import java.time.ZoneId

const val SEC = 1000L
const val MIN = 60 * SEC
const val HOUR = 60 * MIN
/** 12 Jan 2027, 12:00 India time. */
const val NOON = 1_799_735_400_000L
const val GPAY = "com.google.android.apps.nbu.paisa.user"
const val PHONEPE = "com.phonepe.app"
const val BANKAPP = "com.sbi.lotusintouch"
const val GMAIL = "com.google.android.gm"

/** All made up. */
fun sbi(amount: String, who: String, ref: String, acct: String = "1111", date: String? = null) =
  "Dear UPI user A/C X$acct debited by $amount ${if (date != null) "on date $date " else ""}trf to $who Refno $ref If not u? call-1800000000-SBI"

/** An app alert with no ref number, the way the main bug arrives. */
fun paid(amount: String, who: String) = "Paid ₹$amount to $who"

/** One phone, one database, alerts fed through the same [Ledger] the app uses. */
class World(val db: SqlDb = JdbcSqlDb.fresh()) {
  private var clock = NOON
  val ledger = Ledger(db, ZoneId.of("Asia/Kolkata")) { clock++ }

  fun sms(text: String, at: Long = NOON, sent: Long = at, from: String = "VM-SBIUPI"): Outcome =
    ledger.ingest(Alert(Sources.SMS, from, text, receivedAt = at, sentAt = sent))

  fun notif(text: String, at: Long = NOON, pkg: String = GPAY, key: String = "$pkg|$at|$text", whenAt: Long = at): Outcome =
    ledger.ingest(Alert(Sources.NOTIFICATION, pkg, text, receivedAt = at, sentAt = whenAt, postKey = key))

  fun count(sql: String, vararg args: Any?): Long = db.long(sql, *args) ?: 0

  /** The same sum Home, Transactions and Insights show (src/lib/db.ts). */
  fun total(type: String = "DEBIT"): Long = count(
    "SELECT COALESCE(SUM(t.amount_paise),0) FROM payments t LEFT JOIN categories c ON c.id=t.category_id " +
      "WHERE t.type=? AND t.held=0 AND t.out_of_totals IS NULL AND COALESCE(c.skip_totals,0)=0",
    type,
  )

  fun underReview(): Long = count("SELECT COALESCE(SUM(amount_paise),0) FROM payments WHERE held=1")

  /** Payments on his lists. */
  fun rows(): Long = count("SELECT COUNT(*) FROM payments")

  fun openPairs(): List<Pair<Long, Long>> =
    db.query("SELECT tx_a, tx_b FROM pairs WHERE status='OPEN' ORDER BY id").map { it.l("tx_a")!! to it.l("tx_b")!! }

  fun tx(id: Long) = db.one("SELECT * FROM transactions WHERE id=?", id)!!

  fun category(name: String) = db.one("SELECT id FROM categories WHERE name=?", name)!!.l("id")!!

  fun answer(id: Long, category: String = "Food", splits: List<Split> = emptyList(), note: String? = null, amount: Long? = null): Boolean {
    val t = tx(id)
    return ledger.answers.save(
      id,
      Answer(
        type = expo.modules.paishenative.logic.TxType.valueOf(t.s("type")!!), amountPaise = amount ?: t.l("amount_paise")!!,
        categoryId = category(category), needWant = "NEED", note = note, splits = splits, settleFriend = null,
      ),
      NOON,
    )
  }

  /** Every row of every table that holds money or alerts, for "exactly as it was". */
  fun snapshot(): List<String> = listOf("transactions", "evidence", "owed", "owed_payments", "pairs", "flags", "unrecognized", "scanned_sms")
    .flatMap { t -> db.query("SELECT * FROM $t ORDER BY rowid").map { r -> "$t " + r.toSortedMap().toString() } }
}

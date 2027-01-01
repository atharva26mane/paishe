package expo.modules.paishenative.ledger

import expo.modules.paishenative.history.HistoryStore
import expo.modules.paishenative.history.SqlDb
import expo.modules.paishenative.history.l
import expo.modules.paishenative.history.long
import expo.modules.paishenative.history.one
import expo.modules.paishenative.history.s
import expo.modules.paishenative.logic.Banks
import expo.modules.paishenative.logic.Dedupe
import expo.modules.paishenative.logic.Formats
import expo.modules.paishenative.logic.History
import expo.modules.paishenative.logic.Names
import expo.modules.paishenative.logic.NotifFilter
import expo.modules.paishenative.logic.OwnNames
import expo.modules.paishenative.logic.ParseResult
import expo.modules.paishenative.logic.ParsedTx
import expo.modules.paishenative.logic.Roles
import expo.modules.paishenative.logic.Sources
import expo.modules.paishenative.logic.TxParser
import expo.modules.paishenative.logic.TxType
import java.time.Instant
import java.time.ZoneId

/**
 * Every alert goes through here, whatever brought it (live SMS, notification, SMS scan, statement,
 * cash entry). It is kept as evidence first, then matched. His rules (Jan 1):
 *
 *  A. Joined automatically only with proof: the same ref number, amount and type, or the very same
 *     alert delivered again.
 *  B. Same amount and type from different sources within 24 hours, with nothing that says otherwise:
 *     ask him. Counted once until he answers.
 *  C. Never joined: different ref numbers of the same kind, different accounts, debit with credit,
 *     or two separate alerts from one source.
 *
 * Pure Kotlin on [SqlDb], so all of it is JVM tested.
 */
class Ledger(
  val db: SqlDb,
  private val zone: ZoneId = ZoneId.systemDefault(),
  internal val clock: () -> Long = { System.currentTimeMillis() },
) {
  internal val history = HistoryStore(db, clock)
  internal val joins = Joins(this)
  val answers = Answers(this)
  private var inBatch = false

  /**
   * Many alerts in one go (old messages, a statement): all or nothing, and the totals are worked out
   * once at the end.
   */
  fun <T> batch(block: () -> T): T = db.tx {
    val outer = inBatch
    inBatch = true
    val r = try { block() } finally { inBatch = outer }
    recompute()
    r
  }

  // ------------------------------------------------------------ taking an alert in

  /** [claimed]: stored alerts already matched in this import, so two identical lines stay two. */
  fun ingest(a: Alert, claimed: MutableSet<Long> = HashSet()): Outcome {
    if (a.source == Sources.SMS && History.isPersonal(a.sender)) return Outcome(Kind.IGNORED, reason = "personal chat (sent from a phone number)")
    val recorded = record(a, claimed)
    claimed.add(recorded.first)
    val id = recorded.first
    if (recorded.second) {
      val row = db.one("SELECT tx_id, decision FROM evidence WHERE id=?", id)!!
      if (row.s("decision") !in listOf("RAW", "ERROR")) return Outcome(Kind.REPEAT, row.l("tx_id")?.let { current(it) }, id)
    }
    return process(id, a.parsed)
  }

  /**
   * Stores the alert before anything else happens to it, so an error later can't lose it.
   * Returns its id and whether it was already stored.
   */
  fun record(a: Alert, claimed: Set<Long> = emptySet()): Pair<Long, Boolean> = db.tx {
    val key = sourceKey(a.source, a.sender)
    val hash = textHash(a.text)
    val same = sameAlert(a, key, hash, claimed)
      ?: a.legacyText?.takeIf { it != a.text }?.let { sameAlert(a, key, textHash(it), claimed, legacyOnly = true) }
    if (same != null) return@tx same to true
    val id = db.insert(
      "INSERT INTO evidence(source_key,source,sender,raw_text,text_hash,received_at,sent_at,post_key,decision,import_id,stmt_import_id,created_at) " +
        "VALUES(?,?,?,?,?,?,?,?,'RAW',?,?,?)",
      key, a.source, a.sender, a.text, hash, a.receivedAt, a.sentAt, a.postKey, a.importId, a.stmtImportId, clock(),
    )
    id to false
  }

  /** The exact same SMS or notification delivered again. */
  private fun sameAlert(a: Alert, key: String, hash: String, claimed: Set<Long>, legacyOnly: Boolean = false): Long? {
    val rows = db.query("SELECT id, received_at, sent_at, post_key, stmt_import_id FROM evidence WHERE source_key=? AND text_hash=? ORDER BY id DESC", key, hash)
      .filter { it.l("id")!! !in claimed && (!legacyOnly || it["post_key"] == null) }
    for (r in rows) {
      val id = r.l("id")!!
      val sent = r.l("sent_at")
      val gap = kotlin.math.abs(r.l("received_at")!! - a.receivedAt)
      when (a.source) {
        Sources.SMS -> {
          // the network's time stamp is the same however often the phone hands the message over
          if (sent != null && a.sentAt != null) { if (sent == a.sentAt) return id }
          else if (gap <= LEGACY_WINDOW) {
            if (a.sentAt != null) db.exec("UPDATE evidence SET sent_at=? WHERE id=?", a.sentAt, id)
            return id
          }
        }
        Sources.NOTIFICATION -> {
          val postKey = r.s("post_key")
          if (postKey == null) {
            // saved before this version: nothing to compare but the words and the time
            if (gap <= LEGACY_WINDOW) {
              db.exec("UPDATE evidence SET post_key=?, sent_at=? WHERE id=?", a.postKey, a.sentAt, id)
              return id
            }
          } else if (postKey == a.postKey && (sent == a.sentAt || gap < REPOST_MS)) {
            return id
          }
        }
        else -> if (sent == a.sentAt) return id
      }
    }
    return null
  }

  /** Reads a stored alert and decides what it is. Safe to run again after a failure. */
  fun process(evidenceId: Long, preParsed: ParsedTx? = null): Outcome = if (inBatch) decide(evidenceId, preParsed) else try {
    db.tx { decide(evidenceId, preParsed) }
  } catch (t: Throwable) {
    db.exec("UPDATE evidence SET decision='ERROR', reason=? WHERE id=?", t.javaClass.simpleName, evidenceId)
    Outcome(Kind.ERROR, evidenceId = evidenceId, reason = t.javaClass.simpleName)
  }

  /** Alerts stored but never decided (the app was killed, or something failed). */
  fun unfinished(): List<Long> = db.query("SELECT id FROM evidence WHERE decision IN ('RAW','ERROR') ORDER BY id").map { it.l("id")!! }

  private fun decide(id: Long, preParsed: ParsedTx?): Outcome {
    val e = db.one("SELECT * FROM evidence WHERE id=?", id) ?: return Outcome(Kind.ERROR, evidenceId = id)
    val text = e.s("raw_text") ?: ""
    val sender = e.s("sender")
    val source = e.s("source")!!
    val time = e.l("sent_at").takeIf { source == Sources.SMS && it != null && it > 0 } ?: e.l("received_at")!!

    var result: ParseResult = if (preParsed != null) ParseResult.Tx(preParsed) else TxParser.classify(text, sender, source, time)
    if (result == ParseResult.Unrecognized) {
      val rule = history.formatRule(Formats.key(Banks.fromSender(source, sender), text))
      if (rule?.action == "IGNORE") result = ParseResult.Ignored("format")
      if (rule?.action == "TX") history.txFromFormat(text, sender, source, time, rule)?.let { result = ParseResult.Tx(it) }
    }
    return when (val r = result) {
      is ParseResult.Ignored -> {
        if (r.reason == "otp") db.exec("UPDATE evidence SET raw_text=? WHERE id=?", maskCodes(text), id)
        done(id, "IGNORED", r.reason)
        Outcome(Kind.IGNORED, evidenceId = id, reason = r.reason)
      }
      ParseResult.NotMoney -> { done(id, "NOT_MONEY", null); Outcome(Kind.NOT_MONEY, evidenceId = id) }
      ParseResult.Unrecognized -> {
        // an app advert with a price in it is not worth his time
        if (source == Sources.NOTIFICATION && !NotifFilter.isPaymentLike(text)) {
          done(id, "NOT_MONEY", null)
          Outcome(Kind.NOT_MONEY, evidenceId = id)
        } else {
          val bank = Banks.fromSender(source, sender)
          val unrec = db.insert(
            "INSERT INTO unrecognized(raw_text,sender,source,received_at,status,bank,format_key,import_id) VALUES(?,?,?,?,'OPEN',?,?,?)",
            text, sender, source, time, bank, Formats.key(bank, text), e.l("import_id"),
          )
          db.exec("UPDATE evidence SET unrec_id=? WHERE id=?", unrec, id)
          done(id, "UNRECOGNIZED", null)
          Outcome(Kind.UNRECOGNIZED, evidenceId = id)
        }
      }
      is ParseResult.Tx -> place(id, r.tx)
    }
  }

  private fun done(evidenceId: Long, decision: String, reason: String?) {
    db.exec("UPDATE evidence SET decision=?, reason=? WHERE id=?", decision, reason, evidenceId)
  }

  // ------------------------------------------------------------ placing a payment

  /** A stored alert that is a payment: join it with proof, or save it and ask if it might be one we have. */
  internal fun place(evidenceId: Long, p: ParsedTx, byHand: Boolean = false): Outcome {
    val e = db.one("SELECT * FROM evidence WHERE id=?", evidenceId)!!
    val key = e.s("source_key")!!
    db.exec(
      "UPDATE evidence SET type=?, amount_paise=?, name=?, account_last4=?, upi_ref=?, app_txn_id=?, msg_date=? WHERE id=?",
      p.type.name, p.amountPaise, p.merchantOrPerson, p.accountLast4, normRef(p.upiRef), normRef(p.appTxnId), p.msgDate, evidenceId,
    )

    // The same notification with more words ("…Tap to see details"): same key and same time stamp.
    val postKey = e.s("post_key")
    if (postKey != null) {
      val earlier = db.one(
        "SELECT tx_id FROM evidence WHERE id<>? AND source_key=? AND post_key=? AND sent_at IS ? AND type=? AND amount_paise=? AND tx_id IS NOT NULL ORDER BY id DESC LIMIT 1",
        evidenceId, key, postKey, e.l("sent_at"), p.type.name, p.amountPaise,
      )?.l("tx_id")
      if (earlier != null) return attach(evidenceId, current(earlier), p, Kind.REPEAT, "the same notification, updated")
    }

    // Proof: the same number, amount and type.
    val sameNumber = sameNumber(evidenceId, p)
    var conflict: Long? = null
    var askBecauseOfType: Long? = null
    for (r in sameNumber) {
      val tx = current(r.l("tx_id")!!)
      val otherType = TxType.valueOf(r.s("type")!!)
      val sameAmount = r.l("amount_paise") == p.amountPaise
      if (otherType == p.type && sameAmount && accountsAgree(accountsOf(tx), p.accountLast4)) {
        return attach(evidenceId, tx, p, Kind.JOINED, "same ref number, amount and type")
      }
      // a debit and a credit with one ref are the two ends of a transfer, or a reversal: leave them apart
      if (moneyIn(otherType) == moneyIn(p.type)) {
        if (!sameAmount || !accountsAgree(accountsOf(tx), p.accountLast4)) conflict = tx else askBecauseOfType = tx
      }
    }

    val txId = insert(evidenceId, p, byHand)
    db.exec("UPDATE evidence SET tx_id=? WHERE id=?", txId, evidenceId)

    if (conflict != null) {
      flag(txId, "CONFLICT", "Same ref number as payment #$conflict, but the amount or account differs")
    }
    val candidates = candidates(txId, evidenceId).toMutableList()
    askBecauseOfType?.let { if (it !in candidates) candidates.add(it) }
    for (c in candidates) pair(c, txId, repost = e["post_key"] != null && e.s("source_key")!! in sources(c))

    if (p.unknownSender && p.type != TxType.DEBIT && !byHand) {
      flag(txId, "UNKNOWN_SENDER", "Money received, from a sender that is not a bank Paishe knows")
    }
    recompute()

    val deleted = candidates.any { db.long("SELECT COUNT(*) FROM transactions WHERE id=? AND deleted_at IS NOT NULL", it) == 1L }
    val kind = if (candidates.isEmpty()) Kind.NEW else Kind.ASK
    done(evidenceId, kind.name, if (candidates.isEmpty()) "no saved payment matches" else if (deleted) "might be a payment you deleted" else "might be a payment already saved")
    return Outcome(kind, txId, evidenceId, candidates, deletedMatch = deleted)
  }

  private fun sameNumber(evidenceId: Long, p: ParsedTx): List<Map<String, Any?>> {
    val out = mutableListOf<Map<String, Any?>>()
    val cols = "id, tx_id, type, amount_paise, source_key, sender"
    normRef(p.upiRef)?.let {
      out += db.query("SELECT $cols FROM evidence WHERE upi_ref=? AND id<>? AND tx_id IS NOT NULL ORDER BY id", it, evidenceId)
    }
    // an app's own id only means something inside that app
    normRef(p.appTxnId)?.let { appId ->
      val app = appOf(db.one("SELECT source_key FROM evidence WHERE id=?", evidenceId)!!.s("source_key")!!)
      out += db.query("SELECT $cols FROM evidence WHERE app_txn_id=? AND id<>? AND tx_id IS NOT NULL ORDER BY id", appId, evidenceId)
        .filter { appOf(it.s("source_key")!!) == app }
    }
    return out
  }

  /** Puts another alert under a saved payment and fills only what that payment is missing. */
  private fun attach(evidenceId: Long, txId: Long, p: ParsedTx, kind: Kind, reason: String): Outcome {
    db.exec("UPDATE evidence SET tx_id=? WHERE id=?", txId, evidenceId)
    val t = db.one("SELECT * FROM transactions WHERE id=?", txId)!!
    val deleted = t["deleted_at"] != null
    done(evidenceId, kind.name, if (deleted) "$reason as a payment you deleted; not added again" else reason)
    if (!deleted) {
      val changes = fillFrom(t, p, db.one("SELECT stmt_import_id FROM evidence WHERE id=?", evidenceId)!!.l("stmt_import_id"))
      if (changes.isNotEmpty()) {
        val join = db.insert("INSERT INTO joins(keep_id,evidence_id,how,created_at) VALUES(?,?,'PROOF',?)", txId, evidenceId, clock())
        val rec = Recorder(db, join)
        for ((col, v) in changes) rec.set("transactions", txId, col, v)
      }
      recompute()
    }
    return Outcome(kind, txId, evidenceId, reason = reason, deletedMatch = deleted)
  }

  private fun fillFrom(t: Map<String, Any?>, p: ParsedTx, stmtImport: Long?): Map<String, Any?> {
    val f = LinkedHashMap<String, Any?>()
    val edited = (t.l("user_edited") ?: 0) == 1L
    val name = p.merchantOrPerson?.let { if (p.source == STATEMENT) Names.clean(it) else it }
    val old = t.s("merchant")
    if (!edited && !name.isNullOrBlank() && isPoorName(old) && (old.isNullOrBlank() || !isPoorName(name))) {
      f["merchant"] = name
      f["name_key"] = Names.key(Names.clean(name) ?: name)
      if (t.s("merchant_raw").isNullOrBlank()) f["merchant_raw"] = p.merchantOrPerson
    }
    if (t.s("account_last4") == null && p.accountLast4 != null) f["account_last4"] = p.accountLast4
    if (t.s("upi_ref") == null && p.upiRef != null) f["upi_ref"] = p.upiRef
    if (t.s("txn_id") == null && p.appTxnId != null) f["txn_id"] = p.appTxnId
    if (t["balance_after_paise"] == null && p.balanceAfterPaise != null) f["balance_after_paise"] = p.balanceAfterPaise
    val role = p.suggestedRole ?: if (OwnNames.matches(name ?: old, ownNames())) Roles.SELF_TRANSFER else null
    if (t.s("suggested_role") == null && role != null) f["suggested_role"] = role
    return f
  }

  /** Saves the alert as a payment of its own. */
  internal fun insert(evidenceId: Long, p: ParsedTx, byHand: Boolean): Long {
    val e = db.one("SELECT * FROM evidence WHERE id=?", evidenceId)!!
    val sender = e.s("sender")
    val imported = e["import_id"] != null || e["stmt_import_id"] != null
    val statement = e.s("source") == STATEMENT
    val bank = if (statement) statementBank(p, sender) else Banks.fromSender(p.source, p.sender)
    val name = if (imported && !byHand) Names.clean(p.merchantOrPerson) ?: Names.unknown(bank) else p.merchantOrPerson
    val nameKey = Names.key(Names.clean(name) ?: name)
    val kind = HistoryStore.kindFor(p.type)
    val own = OwnNames.matches(p.merchantOrPerson, ownNames())
    val role = p.suggestedRole ?: if (own) Roles.SELF_TRANSFER else null
    var category: Long? = null
    // old messages and statements are filed without asking, so own-account transfers are too; a UPI
    // Lite top-up is his own money moving, and each Lite payment is counted when it is made
    if ((imported || LITE.containsMatchIn(e.s("raw_text") ?: "")) && role == Roles.SELF_TRANSFER) {
      category = db.one("SELECT id FROM categories WHERE kind=? AND role='SELF_TRANSFER' LIMIT 1", kind)?.l("id")
    }
    if (category == null) category = history.ruleCategory(nameKey, kind)
    val now = clock()
    return db.insert(
      "INSERT INTO transactions(type,amount_paise,merchant,account_last4,upi_ref,balance_after_paise,raw_text,source,sender," +
        "occurred_at,created_at,updated_at,category_id,category_by,status,suggested_role,reminded,merchant_raw,name_key,bank," +
        "import_id,stmt_import_id,txn_id,user_edited) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
      p.type.name, p.amountPaise, name, p.accountLast4, p.upiRef, p.balanceAfterPaise, e.s("raw_text"), p.source,
      // a statement's ParsedTx carries the bank in "sender"; the payment shows the app
      if (statement) sender else p.sender,
      paidAt(p), now, now, category, if (category != null) "RULE" else null, if (imported) "IMPORTED" else "PENDING", role,
      if (imported) 1 else 0, p.merchantOrPerson, nameKey, bank, e.l("import_id"), e.l("stmt_import_id"), p.appTxnId,
      if (byHand) 1 else 0,
    )
  }

  /** The day printed in the message wins when it arrived after that day was over. */
  private fun paidAt(p: ParsedTx): Long {
    // the parser reads the printed date in the phone's own time zone
    val printed = Instant.ofEpochMilli(p.msgDate ?: return p.time).atZone(ZoneId.systemDefault()).toLocalDate()
    val arrived = Instant.ofEpochMilli(p.time).atZone(zone).toLocalDate()
    return if (printed < arrived && !printed.isBefore(arrived.minusDays(3))) {
      printed.atTime(23, 59).atZone(zone).toInstant().toEpochMilli()
    } else {
      p.time
    }
  }

  private fun statementBank(p: ParsedTx, appName: String?): String {
    // StatementStore puts the bank the file names (if any) in ParsedTx.sender
    p.sender?.takeIf { it.isNotBlank() && it != appName }?.let { return it }
    val acct = p.accountLast4
    if (!acct.isNullOrBlank()) {
      db.one(
        "SELECT bank, COUNT(*) AS n FROM transactions WHERE account_last4 IS NOT NULL AND (account_last4=? OR account_last4 LIKE ?) " +
          "AND bank IS NOT NULL AND bank NOT IN ('Unknown','Cash','PhonePe','Google Pay','GPay','WhatsApp','App') GROUP BY bank ORDER BY n DESC LIMIT 1",
        acct, "%$acct",
      )?.s("bank")?.let { return it }
    }
    return appName ?: "Unknown"
  }

  // ------------------------------------------------------------ "might be the same"

  /**
   * Saved payments the new one might be: same amount and direction, within 24 hours, not already
   * reported by the same source, and no ref number or account that says otherwise. Best guess first
   * (the closest in time). Deleted ones are included, so they are asked about and not silently re-added.
   */
  internal fun candidates(txId: Long, evidenceId: Long): List<Long> {
    val e = db.one("SELECT * FROM evidence WHERE id=?", evidenceId)!!
    val amount = e.l("amount_paise")!!
    val incoming = moneyIn(TxType.valueOf(e.s("type")!!))
    val at = e.l("received_at")!!
    val key = e.s("source_key")!!
    val postKey = e.s("post_key")
    val paid = db.long("SELECT occurred_at FROM transactions WHERE id=?", txId)!!
    val near = db.query(
      "SELECT e.tx_id AS tx_id, e.type AS type, e.received_at AS received_at, t.occurred_at AS occurred_at " +
        "FROM evidence e JOIN transactions t ON t.id=e.tx_id " +
        "WHERE e.amount_paise=? AND e.tx_id<>? AND t.merged_into IS NULL " +
        "AND (e.received_at BETWEEN ? AND ? OR t.occurred_at BETWEEN ? AND ?)",
      amount, txId, at - DAY, at + DAY, paid - DAY, paid + DAY,
    ).filter { moneyIn(TxType.valueOf(it.s("type")!!)) == incoming }
    val gap = HashMap<Long, Long>()
    for (r in near) {
      val id = r.l("tx_id")!!
      val d = minOf(kotlin.math.abs(r.l("received_at")!! - at), kotlin.math.abs(r.l("occurred_at")!! - paid))
      gap[id] = minOf(d, gap[id] ?: Long.MAX_VALUE)
    }
    return gap.keys.filter { other ->
      // one source reporting twice means two payments, unless it is the same notification posted again
      val repost = postKey != null && db.long(
        "SELECT COUNT(*) FROM evidence WHERE tx_id=? AND source_key=? AND post_key=? AND text_hash=?",
        other, key, postKey, e.s("text_hash"),
      )!! > 0
      (repost || sources(other).none { it == key }) && compatible(txId, other)
    }.sortedWith(compareBy({ gap[it] }, { it }))
  }

  /** No ref number of the same kind, and no account, says these are two different payments. */
  internal fun compatible(a: Long, b: Long): Boolean {
    val ra = refsOf(a)
    val rb = refsOf(b)
    if (ra.isNotEmpty() && rb.isNotEmpty() && ra.none { it in rb }) return false
    val ia = appIdsOf(a)
    val ib = appIdsOf(b)
    for ((app, ids) in ia) if (ib[app] != null && ids.none { it in ib[app]!! }) return false
    val aa = accountsOf(a)
    val ab = accountsOf(b)
    if (aa.isNotEmpty() && ab.isNotEmpty() && aa.none { accountsAgree(ab, it) }) return false
    return true
  }

  internal fun sources(txId: Long): List<String> =
    db.query("SELECT DISTINCT source_key FROM evidence WHERE tx_id=?", txId).map { it.s("source_key")!! }

  private fun refsOf(txId: Long): Set<String> =
    db.query("SELECT DISTINCT upi_ref FROM evidence WHERE tx_id=? AND upi_ref IS NOT NULL", txId).map { it.s("upi_ref")!! }.toSet()

  private fun appIdsOf(txId: Long): Map<String, Set<String>> =
    db.query("SELECT source_key, app_txn_id FROM evidence WHERE tx_id=? AND app_txn_id IS NOT NULL", txId)
      .groupBy({ appOf(it.s("source_key")!!) }, { it.s("app_txn_id")!! }).mapValues { it.value.toSet() }

  private fun accountsOf(txId: Long): Set<String> =
    db.query("SELECT DISTINCT account_last4 FROM evidence WHERE tx_id=? AND account_last4 IS NOT NULL", txId).map { it.s("account_last4")!! }.toSet()

  private fun accountsAgree(known: Set<String>, account: String?): Boolean {
    if (account == null || known.isEmpty()) return true
    // banks mask differently: "XX497" and "X6337" style, so compare the digits both show
    return known.any { val n = minOf(it.length, account.length); it.takeLast(n) == account.takeLast(n) }
  }

  /** [repost]: the newer one is probably the older one's notification posted again. */
  internal fun pair(x: Long, y: Long, repost: Boolean = false) {
    db.exec(
      "INSERT OR IGNORE INTO pairs(tx_a,tx_b,status,repost,created_at) VALUES(?,?,'OPEN',?,?)",
      minOf(x, y), maxOf(x, y), if (repost) 1 else 0, clock(),
    )
  }

  internal fun flag(txId: Long, kind: String, detail: String) {
    db.exec("INSERT OR IGNORE INTO flags(tx_id,kind,detail,status,created_at) VALUES(?,?,?,'OPEN',?)", txId, kind, detail, clock())
  }

  /** The payment [txId] is part of now (itself, or the one it was joined into). */
  fun current(txId: Long): Long {
    var id = txId
    var steps = 0
    while (steps++ < 20) id = db.long("SELECT merged_into FROM transactions WHERE id=? AND merged_into IS NOT NULL", id) ?: return id
    return id
  }

  // ------------------------------------------------------------ what counts

  /**
   * Works out again what is counted. Called after every change; derived only from what is stored, so
   * the order alerts arrived in doesn't matter.
   */
  fun recompute(): Unit = if (inBatch) Unit else db.tx {
    // A failed payment that came back (debit + refund, same ref and amount): neither counts.
    db.exec("UPDATE transactions SET out_of_totals=NULL WHERE out_of_totals='REVERSED'")
    db.exec(
      "UPDATE transactions SET out_of_totals='REVERSED' WHERE id IN (" +
        "SELECT d.id FROM transactions d JOIN transactions r ON r.upi_ref=d.upi_ref AND r.amount_paise=d.amount_paise " +
        "WHERE d.type='DEBIT' AND r.type='REFUND' AND d.deleted_at IS NULL AND d.merged_into IS NULL AND r.deleted_at IS NULL AND r.merged_into IS NULL " +
        "UNION SELECT r.id FROM transactions d JOIN transactions r ON r.upi_ref=d.upi_ref AND r.amount_paise=d.amount_paise " +
        "WHERE d.type='DEBIT' AND r.type='REFUND' AND d.deleted_at IS NULL AND d.merged_into IS NULL AND r.deleted_at IS NULL AND r.merged_into IS NULL)",
    )

    db.exec("UPDATE transactions SET held=0 WHERE held<>0")
    val open = db.query(
      "SELECT p.tx_a AS a, p.tx_b AS b, p.repost AS repost FROM pairs p JOIN transactions x ON x.id=p.tx_a JOIN transactions y ON y.id=p.tx_b " +
        "WHERE p.status='OPEN' AND x.merged_into IS NULL AND y.merged_into IS NULL",
    )
    val parent = HashMap<Long, Long>()
    fun root(x: Long): Long { var i = x; while (parent.getOrPut(i) { i } != i) i = parent[i]!!; return i }
    for (p in open) parent[root(p.l("a")!!)] = root(p.l("b")!!)
    val reposts = open.filter { it.l("repost") == 1L }.map { it.l("b")!! }.toSet()
    for (group in parent.keys.toList().groupBy { root(it) }.values) hold(group, reposts)
    db.exec("UPDATE transactions SET held=1 WHERE id IN (SELECT tx_id FROM flags WHERE kind='UNKNOWN_SENDER' AND status='OPEN')")
  }

  private data class Member(val id: Long, val sources: List<String>, val deleted: Boolean, val answered: Boolean)

  /**
   * One source never reports a payment twice, so a group of look-alikes holds at least as many real
   * payments as its busiest source has in it. That many are counted; the rest wait.
   */
  private fun hold(ids: List<Long>, reposts: Set<Long>) {
    val members = ids.sorted().map { id ->
      val t = db.one("SELECT deleted_at, status, user_edited FROM transactions WHERE id=?", id)!!
      // a notification posted again adds nothing to how many payments there were
      val from = if (id in reposts) emptyList() else sources(id)
      Member(id, from, t["deleted_at"] != null, t.s("status") == "DONE" || t.l("user_edited") == 1L)
    }
    val bySource = members.flatMap { m -> m.sources.map { it to m } }.groupBy({ it.first }, { it.second })
    val k = bySource.values.maxOfOrNull { it.size } ?: 1
    // of the busiest sources, count the one whose payments he has done most with
    val best = bySource.entries.filter { it.value.size == k }.maxWithOrNull(
      compareBy<Map.Entry<String, List<Member>>>({ e -> e.value.count { it.deleted } }, { e -> e.value.count { it.answered } })
        .thenByDescending { e -> e.value.minOf { it.id } },
    )
    val counted = best?.value?.map { it.id }?.toSet() ?: setOf(members.first().id)
    for (m in members) if (m.id !in counted) db.exec("UPDATE transactions SET held=1 WHERE id=?", m.id)
  }

  // ------------------------------------------------------------ "Same payment?" and undo

  /** [keepId]: whose details to keep, needed only when the two disagree. */
  fun decidePair(x: Long, y: Long, same: Boolean, keepId: Long? = null): Decided = joins.decide(x, y, same, keepId)

  /** Takes a join apart again. */
  fun undoJoin(joinId: Long): Boolean = joins.undo(joinId)

  /** "These were two payments": an alert joined by its number becomes a payment of its own. */
  fun separate(evidenceId: Long): Long? = joins.separate(evidenceId)

  /** A question about one payment ("is this real?", "number clash") is answered. */
  fun resolveFlag(txId: Long, kind: String, keep: Boolean) = db.tx {
    db.exec("UPDATE flags SET status='DONE' WHERE tx_id=? AND kind=?", txId, kind)
    if (!keep) answers.delete(txId)
    recompute()
  }

  // ------------------------------------------------------------ Unrecognized

  /**
   * He says what an unclear message was. It goes through the same matching as any alert, so it can't
   * add a payment a second time. Returns the payment it belongs to now.
   */
  fun convertUnrecognized(unrecId: Long, type: TxType, amountPaise: Long, merchant: String?, byHand: Boolean = true): Outcome? = db.tx {
    val u = db.one("SELECT * FROM unrecognized WHERE id=? AND status='OPEN'", unrecId) ?: return@tx null
    val text = u.s("raw_text") ?: ""
    val source = u.s("source") ?: Sources.SMS
    val sender = u.s("sender")
    val time = u.l("received_at")!!
    var ev = db.one("SELECT id FROM evidence WHERE unrec_id=? ORDER BY id LIMIT 1", unrecId)?.l("id")
    if (ev == null) {
      ev = db.insert(
        "INSERT INTO evidence(source_key,source,sender,raw_text,text_hash,received_at,decision,unrec_id,import_id,created_at) VALUES(?,?,?,?,?,?,'RAW',?,?,?)",
        sourceKey(source, sender), source, sender, text, textHash(text), time, unrecId, u.l("import_id"), clock(),
      )
    }
    val ref = TxParser.refIn(text)
    val p = ParsedTx(
      type = type, amountPaise = amountPaise, merchantOrPerson = merchant, accountLast4 = TxParser.accountIn(text), upiRef = ref,
      balanceAfterPaise = null, rawText = text, source = source, sender = sender, time = time,
      suggestedRole = if (type == TxType.REFUND) Roles.REFUND else null,
    )
    val out = place(ev, p, byHand)
    db.exec("UPDATE unrecognized SET status='CONVERTED', tx_id=? WHERE id=?", out.txId, unrecId)
    db.exec("UPDATE scanned_sms SET kind='TX', tx_id=? WHERE unrec_id=?", out.txId, unrecId)
    out
  }

  // ------------------------------------------------------------ helpers

  internal fun ownNames(): List<String> {
    val json = db.one("SELECT value FROM settings WHERE key='own_names'")?.s("value") ?: return emptyList()
    return Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(json).map { it.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\") }.toList()
  }

  companion object {
    const val STATEMENT = "STATEMENT"
    private val LITE = Regex("upi\\s*lite", RegexOption.IGNORE_CASE)
    const val DAY = 24 * 60 * 60 * 1000L
    /** A notification posted again within seconds with the same words is the same one. */
    const val REPOST_MS = 10_000L
    private const val LEGACY_WINDOW = 36 * 60 * 60 * 1000L

    fun moneyIn(t: TxType) = t != TxType.DEBIT

    fun normRef(s: String?): String? = s?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }

    /** "Two separate alerts from the same source": the bank for SMS, the app for notifications and statements. */
    fun sourceKey(source: String, sender: String?): String = when (source) {
      Sources.SMS -> "SMS:" + Banks.fromSender(source, sender)
      Sources.NOTIFICATION -> "NOTIF:" + (sender ?: "?")
      STATEMENT -> "STMT:" + (sender ?: "?")
      else -> source
    }

    private fun appOf(sourceKey: String): String {
      val s = sourceKey.lowercase()
      return when {
        "phonepe" in s -> "phonepe"
        "google pay" in s || "paisa.user" in s || "gpay" in s -> "gpay"
        else -> sourceKey
      }
    }

    fun textHash(text: String): String = Dedupe.messageHash("", null, text)

    fun maskCodes(text: String): String = text.replace(Regex("(?<![\\d.,])\\d{4,8}(?![\\d]|[.,]\\d)"), "••••")

    fun isPoorName(s: String?): Boolean {
      val t = s?.trim().orEmpty()
      if (t.isEmpty()) return true
      if (t.startsWith("unknown", ignoreCase = true)) return true
      if (Regex("^[\\w.\\-]+@[\\w.\\-]+$").matches(t)) return true
      val letters = t.count { it.isLetter() }
      val digits = t.count { it.isDigit() }
      return letters < 3 || digits > letters
    }
  }
}

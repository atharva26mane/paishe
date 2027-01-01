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
import expo.modules.paishenative.logic.Refs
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
    // the second half of an old join has no sender, so its words are all there is to go by
    val rows = db.query(
      "SELECT id, received_at, sent_at, post_key, sender FROM evidence WHERE text_hash=? AND (source_key=? OR (source=? AND sender IS NULL AND decision='LEGACY')) ORDER BY id DESC",
      hash, key, a.source,
    ).filter { it.l("id")!! !in claimed && (!legacyOnly || it["post_key"] == null) }
      .sortedBy { kotlin.math.abs(it.l("received_at")!! - a.receivedAt) }
    for (r in rows) {
      val id = r.l("id")!!
      val sent = r.l("sent_at")
      val gap = kotlin.math.abs(r.l("received_at")!! - a.receivedAt)
      fun recognised(): Long {
        if (r["sender"] == null && a.sender != null) db.exec("UPDATE evidence SET source_key=?, sender=? WHERE id=?", key, a.sender, id)
        return id
      }
      when (a.source) {
        Sources.SMS -> {
          // the network's time stamp is the same however often the phone hands the message over
          if (sent != null && a.sentAt != null) { if (sent == a.sentAt) return id }
          else if (sent != null) { if (gap <= LEGACY_WINDOW) return id }
          // saved by an earlier version without the network's time stamp. The same words hours apart
          // can be a second real payment, so the times must agree when this copy has both.
          else if (if (a.sentAt == null) gap <= LEGACY_WINDOW else minOf(gap, kotlin.math.abs(r.l("received_at")!! - a.sentAt)) <= LEGACY_SMS_MS) {
            if (a.sentAt != null) db.exec("UPDATE evidence SET sent_at=? WHERE id=?", a.sentAt, id)
            return recognised()
          }
        }
        Sources.NOTIFICATION -> {
          val postKey = r.s("post_key")
          if (postKey == null) {
            // saved before this version, with the time it was posted: still in the shade if that is the
            // same. Posted at another time it may be a new payment, so that is asked (see candidates).
            if (gap <= LEGACY_NOTIF_MS) {
              db.exec("UPDATE evidence SET post_key=?, sent_at=? WHERE id=?", a.postKey, a.sentAt, id)
              return recognised()
            }
          } else if (postKey == a.postKey && (sent == a.sentAt || gap < REPOST_MS)) {
            return id
          }
        }
        // a statement line has its own date in it
        else -> if (sent == null || sent == a.sentAt) return id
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
    fun find(col: String, ref: String): List<Map<String, Any?>> {
      val all = Refs.spellings(ref)
      return db.query("SELECT $cols FROM evidence WHERE $col IN (${marks(all.size)}) AND id<>? AND tx_id IS NOT NULL ORDER BY id", *all.toTypedArray(), evidenceId)
    }
    normRef(p.upiRef)?.let { out += find("upi_ref", it) }
    // an app's own id only means something inside that app
    normRef(p.appTxnId)?.let { appId ->
      val app = appOf(db.one("SELECT source_key FROM evidence WHERE id=?", evidenceId)!!.s("source_key")!!)
      out += find("app_txn_id", appId).filter { appOf(it.s("source_key")!!) == app }
    }
    return out
  }

  /** Puts another alert under a saved payment and fills only what that payment is missing. */
  private fun attach(evidenceId: Long, txId: Long, p: ParsedTx, kind: Kind, reason: String): Outcome {
    db.exec("UPDATE evidence SET tx_id=? WHERE id=?", txId, evidenceId)
    val t = db.one("SELECT * FROM transactions WHERE id=?", txId)!!
    val deleted = t["deleted_at"] != null
    done(evidenceId, kind.name, if (deleted) "$reason as a payment you deleted; not added again" else reason)
    if (deleted) return Outcome(kind, txId, evidenceId, reason = reason, deletedMatch = true)

    var join: Recorder? = null
    val rec = { join ?: Recorder(db, db.insert("INSERT INTO joins(keep_id,evidence_id,how,created_at) VALUES(?,?,'PROOF',?)", txId, evidenceId, clock())).also { join = it } }
    for ((col, v) in fillFrom(t, p, db.one("SELECT stmt_import_id FROM evidence WHERE id=?", evidenceId)!!.l("stmt_import_id"))) {
      rec().set("transactions", txId, col, v)
    }
    // what this alert knows can settle open questions about the payment, or raise new ones, just as
    // if it had come first
    val now = linkProven(evidenceId, txId, p)
    joins.closeImpossible(now, rec)
    val postKey = db.one("SELECT post_key FROM evidence WHERE id=?", evidenceId)?.s("post_key")
    val key = db.one("SELECT source_key FROM evidence WHERE id=?", evidenceId)!!.s("source_key")!!
    for (c in candidates(now, evidenceId)) pair(c, now, repost = postKey != null && key in sources(c))
    recompute()
    return Outcome(kind, now, evidenceId, reason = reason)
  }

  /** The alert's numbers can also be on another saved payment: then the two are proven to be one. */
  private fun linkProven(evidenceId: Long, txId: Long, p: ParsedTx): Long {
    var id = txId
    for (r in sameNumber(evidenceId, p)) {
      val other = current(r.l("tx_id")!!)
      if (other == id || r.s("type") != p.type.name || r.l("amount_paise") != p.amountPaise) continue
      if (!compatible(id, other) || saidDifferent(id, other)) continue
      if (db.long("SELECT COUNT(*) FROM transactions WHERE id IN (?,?) AND deleted_at IS NOT NULL", id, other) != 0L) continue
      id = joins.joinProven(id, other, "PROOF")
    }
    return id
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
    // two lookups instead of one OR, so each can use an index
    val cols = "e.tx_id AS tx_id, e.type AS type, e.received_at AS received_at, t.occurred_at AS occurred_at"
    val near = db.query(
      "SELECT $cols FROM evidence e CROSS JOIN transactions t ON t.id=e.tx_id " +
        "WHERE e.amount_paise=? AND e.received_at BETWEEN ? AND ? AND e.tx_id<>? AND t.merged_into IS NULL " +
        "UNION SELECT $cols FROM transactions t CROSS JOIN evidence e ON e.tx_id=t.id " +
        "WHERE t.occurred_at BETWEEN ? AND ? AND +e.amount_paise=? AND t.id<>? AND t.merged_into IS NULL",
      amount, at - DAY, at + DAY, txId, paid - DAY, paid + DAY, amount, txId,
    ).filter { moneyIn(TxType.valueOf(it.s("type")!!)) == incoming }
    val gap = HashMap<Long, Long>()
    for (r in near) {
      val id = r.l("tx_id")!!
      val d = minOf(kotlin.math.abs(r.l("received_at")!! - at), kotlin.math.abs(r.l("occurred_at")!! - paid))
      gap[id] = minOf(d, gap[id] ?: Long.MAX_VALUE)
    }
    if (gap.isEmpty()) return emptyList()
    val mine = known(txId)
    return gap.keys.filter { other ->
      val theirs = known(other)
      // one source reporting twice means two payments, unless it is the same notification posted again
      // (an earlier version didn't keep what tells them apart)
      val repost = postKey != null && theirs.alerts.any {
        it.s("source_key") == key && it.s("text_hash") == e.s("text_hash") &&
          (it.s("post_key") == postKey || (it["post_key"] == null && it.s("decision") == "LEGACY"))
      }
      (repost || mine.sources.none { it in theirs.sources }) && compatible(mine, theirs)
    }.sortedWith(compareBy({ gap[it] }, { it }))
  }

  /** Everything the alerts of one payment say about which payment it is. */
  private class Known(val alerts: List<Map<String, Any?>>) {
    val sources = alerts.map { it.s("source_key")!! }.toSet()
    val refs = alerts.mapNotNull { Refs.key(it.s("upi_ref")) }.toSet()
    val accounts = alerts.mapNotNull { it.s("account_last4") }.toSet()
    val appIds = alerts.filter { it["app_txn_id"] != null }
      .groupBy({ appOf(it.s("source_key")!!) }, { Refs.key(it.s("app_txn_id"))!! }).mapValues { it.value.toSet() }
  }

  private fun known(txId: Long) =
    Known(db.query("SELECT source_key, post_key, text_hash, decision, upi_ref, app_txn_id, account_last4 FROM evidence WHERE tx_id=?", txId))

  /** No ref number of the same kind, and no account, says these are two different payments. */
  internal fun compatible(a: Long, b: Long): Boolean = compatible(known(a), known(b))

  private fun compatible(a: Known, b: Known): Boolean {
    if (a.refs.isNotEmpty() && b.refs.isNotEmpty() && a.refs.none { it in b.refs }) return false
    for ((app, ids) in a.appIds) if (b.appIds[app] != null && ids.none { it in b.appIds[app]!! }) return false
    if (a.accounts.isNotEmpty() && b.accounts.isNotEmpty() && a.accounts.none { accountsAgree(b.accounts, it) }) return false
    return true
  }

  internal fun sources(txId: Long): List<String> =
    db.query("SELECT DISTINCT source_key FROM evidence WHERE tx_id=?", txId).map { it.s("source_key")!! }

  /** As [Refs.key]. */
  internal fun refsOf(txId: Long): Set<String> =
    db.query("SELECT DISTINCT upi_ref FROM evidence WHERE tx_id=? AND upi_ref IS NOT NULL", txId).mapNotNull { Refs.key(it.s("upi_ref")) }.toSet()

  private fun accountsOf(txId: Long): Set<String> =
    db.query("SELECT DISTINCT account_last4 FROM evidence WHERE tx_id=? AND account_last4 IS NOT NULL", txId).map { it.s("account_last4")!! }.toSet()

  private fun accountsAgree(known: Set<String>, account: String?): Boolean {
    if (account == null || known.isEmpty()) return true
    // banks mask differently: "XX222" and "X1111" style, so compare the digits both show
    return known.any { val n = minOf(it.length, account.length); it.takeLast(n) == account.takeLast(n) }
  }

  /** [repost]: the newer one is probably the older one's notification posted again. */
  internal fun pair(x: Long, y: Long, repost: Boolean = false) {
    if (x == y || saidDifferent(x, y)) return
    db.exec(
      "INSERT OR IGNORE INTO pairs(tx_a,tx_b,status,repost,created_at) VALUES(?,?,'OPEN',?,?)",
      minOf(x, y), maxOf(x, y), if (repost) 1 else 0, clock(),
    )
  }

  /** He already said these two are different, maybe before one of them was joined into what it is now. */
  private fun saidDifferent(x: Long, y: Long): Boolean {
    val xs = withJoined(x)
    val ys = withJoined(y).toSet()
    return xs.any { a ->
      db.query("SELECT tx_a, tx_b FROM pairs WHERE status='DIFFERENT' AND (tx_a=? OR tx_b=?)", a, a)
        .any { (if (it.l("tx_a") == a) it.l("tx_b") else it.l("tx_a")) in ys }
    }
  }

  /** A payment and every payment joined into it. */
  private fun withJoined(txId: Long): List<Long> {
    val all = mutableListOf(txId)
    var i = 0
    while (i < all.size) for (r in db.query("SELECT id FROM transactions WHERE merged_into=?", all[i++])) if (r.l("id")!! !in all) all.add(r.l("id")!!)
    return all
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
    val refunds = db.query("SELECT id, upi_ref, amount_paise FROM payments WHERE type='REFUND' AND upi_ref IS NOT NULL")
    val reversed = HashSet<Long>()
    // SQLite takes at most 999 values in one go
    for (some in refunds.chunked(50)) {
      val refs = some.flatMap { Refs.spellings(it.s("upi_ref")!!) }.distinct()
      fun Map<String, Any?>.what() = Refs.key(s("upi_ref")) to l("amount_paise")
      val debits = db.query("SELECT id, upi_ref, amount_paise FROM payments WHERE type='DEBIT' AND upi_ref IN (${marks(refs.size)})", *refs.toTypedArray())
        .groupBy { it.what() }
      for (r in some) debits[r.what()]?.let { same -> reversed.add(r.l("id")!!); same.forEach { reversed.add(it.l("id")!!) } }
    }
    for (id in reversed) db.exec("UPDATE transactions SET out_of_totals='REVERSED' WHERE id=?", id)

    val unknown = db.query("SELECT tx_id FROM flags WHERE kind='UNKNOWN_SENDER' AND status='OPEN'").map { it.l("tx_id")!! }.toSet()
    val open = db.query("SELECT tx_a, tx_b FROM pairs WHERE status='OPEN'").map { it.l("tx_a")!! to it.l("tx_b")!! }
    val nodes = db.query(
      "SELECT id, occurred_at, deleted_at, out_of_totals, status, user_edited FROM transactions WHERE merged_into IS NULL AND " +
        "id IN (SELECT tx_a FROM pairs WHERE status='OPEN' UNION SELECT tx_b FROM pairs WHERE status='OPEN')",
    ).filter { it.l("id") !in unknown } // not counted anyway, so it can't stand in for one that is
      .map {
        Counting.Node(
          it.l("id")!!, it.l("occurred_at")!!, gone = it["deleted_at"] != null || it.s("out_of_totals") == "REVERSED",
          answered = it.s("status") == "DONE" || it.l("user_edited") == 1L,
        )
      }
    val hold = Counting.held(nodes, open) + unknown
    val before = db.query("SELECT id FROM transactions WHERE held<>0").map { it.l("id")!! }.toSet()
    for (id in before - hold) db.exec("UPDATE transactions SET held=0 WHERE id=?", id)
    for (id in hold - before) db.exec("UPDATE transactions SET held=1 WHERE id=?", id)
  }

  // ------------------------------------------------------------ "Same payment?" and undo

  /** [keepId]: whose details to keep, needed only when the two disagree. */
  fun decidePair(x: Long, y: Long, same: Boolean, keepId: Long? = null): Decided = joins.decide(x, y, same, keepId)

  /** Takes a join apart again. */
  fun undoJoin(joinId: Long): Boolean = joins.undo(joinId)

  /** "These were two payments": an alert joined by its number becomes a payment of its own. */
  fun separate(evidenceId: Long): Long? = joins.separate(evidenceId)

  /**
   * Before an import is undone: takes its payments out of the ones they were joined into, so they can go.
   * One that something else also reported, or that he edited, stays joined. [column]: import_id or stmt_import_id.
   */
  internal fun releaseImport(column: String, importId: Long) {
    for (j in db.query(
      "SELECT j.id AS id FROM joins j JOIN transactions d ON d.id=j.drop_id WHERE j.undone_at IS NULL AND d.$column=? AND d.user_edited=0 " +
        "AND NOT EXISTS (SELECT 1 FROM join_changes c JOIN evidence e ON e.id=c.row_id WHERE c.join_id=j.id AND c.tbl='evidence' AND COALESCE(e.$column,-1)<>?) " +
        "ORDER BY j.id DESC",
      importId, importId,
    )) joins.undo(j.l("id")!!)
  }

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
    private fun marks(n: Int) = List(n) { "?" }.joinToString(",")

    const val STATEMENT = "STATEMENT"
    private val LITE = Regex("upi\\s*lite", RegexOption.IGNORE_CASE)
    const val DAY = 24 * 60 * 60 * 1000L
    /** A notification posted again within seconds with the same words is the same one. */
    const val REPOST_MS = 10_000L
    private const val LEGACY_WINDOW = 36 * 60 * 60 * 1000L
    private const val LEGACY_SMS_MS = 10 * 60 * 1000L
    private const val LEGACY_NOTIF_MS = 60 * 1000L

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

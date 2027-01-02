package expo.modules.paishenative.history

import expo.modules.paishenative.ledger.Alert
import expo.modules.paishenative.ledger.Kind
import expo.modules.paishenative.ledger.Ledger
import expo.modules.paishenative.logic.Banks
import expo.modules.paishenative.logic.Formats
import expo.modules.paishenative.logic.History
import expo.modules.paishenative.logic.Names
import expo.modules.paishenative.logic.OwnNames
import expo.modules.paishenative.logic.ParseResult
import expo.modules.paishenative.logic.ParsedTx
import expo.modules.paishenative.logic.Roles
import expo.modules.paishenative.logic.Sources
import expo.modules.paishenative.logic.TxParser
import expo.modules.paishenative.logic.TxType

/** One SMS from the phone's inbox. [id] is the inbox row id, [date] the time the phone got it. */
data class SmsMsg(
  val id: Long, val address: String?, val body: String, val date: Long,
  /** The network's time stamp, the same one the live receiver got. 0 if the phone doesn't keep it. */
  val dateSent: Long = 0,
)

data class ImportRow(
  val id: Long,
  val status: String,
  val totalEstimate: Long,
  val cursorDate: Long,
  val cursorId: Long,
  val checked: Long,
)

data class Preview(
  val importId: Long,
  val checked: Long,
  val found: Int,
  val newCount: Int,
  val already: Int,
  val notUnderstood: Int,
  val personal: Long,
  val from: Long?,
  val to: Long?,
  val spent: Long,
  val earned: Long,
  val refunds: Long,
  val leftOut: Int,
  /** Of the new ones: how many might already be saved, and will wait in Needs review. */
  val toReview: Int = 0,
)

data class CommitResult(val imported: Int, val already: Int, val unrecognized: Int)

data class UndoResult(val removed: Int, val kept: Int, val unrecognizedRemoved: Int)

/**
 * SMS history scan: staging, preview, import, undo. Also name joins, "category once per name" rules
 * and Unrecognized formats, which the live pipeline uses too.
 *
 * Rules (his message, Dec 22):
 *  - old messages never create popups, notifications or reminders: they are saved as IMPORTED.
 *  - scanning again never adds the same SMS twice (scanned_sms), and duplicates of what is already
 *    in Paishe are matched with the live duplicate rules (ref first) without overwriting anything.
 *  - personal chats (phone-number senders) are never parsed or stored.
 */
class HistoryStore(val db: SqlDb, private val clock: () -> Long = { System.currentTimeMillis() }) {

  // ------------------------------------------------------------ imports

  fun activeImport(): ImportRow? =
    db.one("SELECT * FROM imports WHERE status IN ('SCANNING','READY') ORDER BY id DESC LIMIT 1")?.let { toImport(it) }

  fun getImport(id: Long): ImportRow? = db.one("SELECT * FROM imports WHERE id=?", id)?.let { toImport(it) }

  private fun toImport(r: Map<String, Any?>) = ImportRow(
    id = r.l("id")!!, status = r.s("status")!!, totalEstimate = r.l("total_estimate") ?: 0,
    cursorDate = r.l("cursor_date") ?: -1, cursorId = r.l("cursor_id") ?: -1, checked = r.l("checked") ?: 0,
  )

  /** Starts a scan, or returns the one already running / waiting for review. */
  fun startImport(totalEstimate: Long): Long = db.tx {
    activeImport()?.id ?: db.insert(
      "INSERT INTO imports(status, started_at, total_estimate) VALUES('SCANNING', ?, ?)",
      clock(), totalEstimate,
    )
  }

  fun cancel(importId: Long) = db.tx {
    db.exec("DELETE FROM import_staging WHERE import_id=?", importId)
    db.exec("UPDATE imports SET status='CANCELLED', finished_at=? WHERE id=? AND status IN ('SCANNING','READY')", clock(), importId)
  }

  /** "My own names" setting, a JSON list of strings (read without org.json so JVM tests run it too). */
  private fun ownNames(): List<String> {
    val json = db.one("SELECT value FROM settings WHERE key='own_names'")?.s("value") ?: return emptyList()
    return Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(json).map { it.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\") }.toList()
  }

  /**
   * One batch of inbox messages (oldest first). Stages what it finds and moves the cursor, all in one
   * transaction, so a scan killed half way resumes exactly where it stopped. Returns false if the scan
   * was cancelled meanwhile.
   */
  fun processBatch(importId: Long, msgs: List<SmsMsg>): Boolean = db.tx {
    val imp = getImport(importId)
    if (imp == null || imp.status != "SCANNING") return@tx false
    val own = ownNames()
    var personal = 0
    var ignored = 0
    var known = 0
    for (m in msgs) {
      // never go back past the cursor (a resumed scan may be handed the last batch again)
      if (m.date < imp.cursorDate || (m.date == imp.cursorDate && m.id <= imp.cursorId)) continue
      if (History.isPersonal(m.address)) {
        personal++
        continue
      }
      val key = History.smsKey(m.address, m.date, m.body)
      if (db.one("SELECT 1 AS x FROM scanned_sms WHERE sms_key=?", key) != null) {
        known++
        continue
      }
      val bank = Banks.fromSender(Sources.SMS, m.address)
      val parsed: ParsedTx? = when (val r = TxParser.classify(m.body, m.address, Sources.SMS, m.date)) {
        is ParseResult.Tx -> r.tx
        ParseResult.Unrecognized -> {
          val fk = Formats.key(bank, m.body)
          val rule = formatRule(fk)
          when (rule?.action) {
            "IGNORE" -> null.also { ignored++ }
            "TX" -> txFromFormat(m.body, m.address, Sources.SMS, m.date, rule)
            else -> {
              stage(importId, key, "UNREC", null, m, bank, fk, own)
              null
            }
          }
        }
        else -> null.also { ignored++ }
      }
      if (parsed != null) stage(importId, key, "TX", parsed, m, bank, null, own)
    }
    val processed = msgs.filter { it.date > imp.cursorDate || (it.date == imp.cursorDate && it.id > imp.cursorId) }
    val last = msgs.lastOrNull()
    db.exec(
      "UPDATE imports SET checked=checked+?, personal=personal+?, ignored=ignored+?, known=known+?, cursor_date=?, cursor_id=? WHERE id=?",
      processed.size, personal, ignored, known, last?.date ?: imp.cursorDate, last?.id ?: imp.cursorId, importId,
    )
    true
  }

  private fun stage(importId: Long, key: String, kind: String, p: ParsedTx?, m: SmsMsg, bank: String, fk: String?, own: List<String>) {
    if (p == null) {
      db.exec(
        "INSERT OR IGNORE INTO import_staging(import_id,sms_key,kind,raw_text,sender,bank,format_key,occurred_at,sent_at) VALUES(?,?,?,?,?,?,?,?,?)",
        importId, key, kind, m.body, m.address, bank, fk, m.date, m.dateSent.takeIf { it > 0 },
      )
      return
    }
    val name = Names.clean(p.merchantOrPerson) ?: Names.unknown(bank)
    var role = p.suggestedRole
    if (role == null && OwnNames.matches(p.merchantOrPerson, own)) role = Roles.SELF_TRANSFER
    db.exec(
      "INSERT OR IGNORE INTO import_staging(import_id,sms_key,kind,type,amount_paise,merchant,merchant_raw,name_key,account_last4,upi_ref," +
        "balance_after_paise,raw_text,sender,bank,occurred_at,suggested_role,sent_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
      importId, key, kind, p.type.name, p.amountPaise, name, p.merchantOrPerson, Names.key(name), p.accountLast4, p.upiRef,
      p.balanceAfterPaise, m.body, m.address, bank, m.date, role, m.dateSent.takeIf { it > 0 },
    )
  }

  fun finishScan(importId: Long) {
    db.exec("UPDATE imports SET status='READY', finished_at=? WHERE id=? AND status='SCANNING'", clock(), importId)
  }

  // ------------------------------------------------------------ after an app update

  /**
   * SMS that came in while the app was being updated (the live receiver wasn't there for them): the
   * normal scan and import, but starting at [since] instead of the inbox's first message. The usual
   * rules keep out what Paishe already has (same SMS seen, the live receiver's copy, same ref).
   * Saved as Imported (no popups), listed in Past imports with Undo. Nothing new = nothing saved and
   * nothing listed. Never runs beside another scan: one that is open is left alone ([CatchUp.SCAN_OPEN]).
   */
  fun catchUp(since: Long, source: SmsSource): CatchUp {
    val id = db.tx {
      if (activeImport() != null) null
      else db.insert(
        "INSERT INTO imports(status, started_at, total_estimate, cursor_date, cursor_id) VALUES('SCANNING', ?, 0, ?, -1)",
        clock(), since,
      )
    } ?: return CatchUp(CatchUp.SCAN_OPEN)
    try {
      // false: he cancelled it in Scan old messages meanwhile
      if (!HistoryScanner(this, source).run(id)) return CatchUp(CatchUp.STOPPED)
      val p = preview(id)
      if (p.newCount == 0 && p.notUnderstood == 0) {
        cancel(id) // nothing to add: no empty import in Past imports
        return CatchUp(CatchUp.DONE, 0, p.already, 0, p.checked)
      }
      val r = commit(id, null)
      return CatchUp(CatchUp.DONE, r.imported, r.already, r.unrecognized, p.checked)
    } catch (t: Throwable) {
      // only this check's own staging rows go; it must not stay open and take over his next scan
      try {
        cancel(id)
      } catch (_: Throwable) {
      }
      throw t
    }
  }

  data class CatchUp(val status: String, val added: Int = 0, val already: Int = 0, val unclear: Int = 0, val checked: Long = 0) {
    companion object {
      const val DONE = "done"
      const val SCAN_OPEN = "scanOpen"
      const val STOPPED = "stopped"
    }
  }

  // ------------------------------------------------------------ preview / import / undo

  private data class Applied(val fresh: Int, val already: Int, val unrec: Int, val toReview: Int, val found: Int)

  /** Puts the staged messages through the same matching as live alerts, oldest first. */
  private fun apply(ledger: Ledger, importId: Long): Applied = ledger.batch {
    val claimed = HashSet<Long>()
    val now = clock()
    var fresh = 0
    var already = 0
    var unrec = 0
    var toReview = 0
    var found = 0
    for (r in db.query("SELECT * FROM import_staging WHERE import_id=? ORDER BY occurred_at, id", importId)) {
      val key = r.s("sms_key")!!
      val isTx = r.s("kind") == "TX"
      if (isTx) found++
      if (db.one("SELECT 1 AS x FROM scanned_sms WHERE sms_key=?", key) != null) {
        if (isTx) already++
        continue
      }
      val at = r.l("occurred_at")!!
      val out = ledger.ingest(
        Alert(Sources.SMS, r.s("sender"), r.s("raw_text")!!, receivedAt = at, sentAt = r.l("sent_at"), importId = importId),
        claimed,
      )
      var kind = "KNOWN"
      var unrecId: Long? = null
      when (out.kind) {
        Kind.NEW, Kind.ASK -> {
          fresh++
          if (out.kind == Kind.ASK) toReview++
          kind = "TX"
        }
        Kind.UNRECOGNIZED -> {
          unrec++
          kind = "UNREC"
          unrecId = db.one("SELECT unrec_id FROM evidence WHERE id=?", out.evidenceId)?.l("unrec_id")
        }
        Kind.REPEAT, Kind.JOINED -> {
          if (isTx) already++
          if (out.txId != null && db.one("SELECT 1 AS x FROM transactions WHERE id=? AND import_id=?", out.txId, importId) != null) kind = "DUP"
        }
        else -> kind = "IGNORED"
      }
      db.exec(
        "INSERT OR IGNORE INTO scanned_sms(sms_key,import_id,kind,tx_id,unrec_id,created_at) VALUES(?,?,?,?,?,?)",
        key, importId, kind, out.txId, unrecId, now,
      )
    }
    Applied(fresh, already, unrec, toReview, found)
  }

  /** Thrown to undo a trial import once its numbers have been read. */
  private class TrialRun(val preview: Preview) : RuntimeException()

  /**
   * What the Import button would do: the import itself, run and then rolled back, so the numbers can't
   * differ from what gets saved. Totals leave out self transfers, reversed payments and held ones.
   */
  fun preview(importId: Long): Preview {
    val imp = db.one("SELECT * FROM imports WHERE id=?", importId) ?: error("No such scan")
    try {
      db.tx<Unit> {
        val a = apply(Ledger(db, clock = clock), importId)
        val counted = "FROM payments t LEFT JOIN categories c ON c.id=t.category_id WHERE t.import_id=$importId " +
          "AND t.out_of_totals IS NULL AND COALESCE(c.skip_totals,0)=0 AND t.held=0"
        fun sum(type: TxType) = db.long("SELECT COALESCE(SUM(t.amount_paise),0) $counted AND t.type=?", type.name) ?: 0L
        val times = db.one("SELECT MIN(occurred_at) AS a, MAX(occurred_at) AS b FROM import_staging WHERE import_id=? AND kind='TX'", importId)
        val leftOut = db.long(
          "SELECT COUNT(*) FROM payments t LEFT JOIN categories c ON c.id=t.category_id WHERE t.import_id=? " +
            "AND (t.out_of_totals IS NOT NULL OR COALESCE(c.skip_totals,0)=1)",
          importId,
        ) ?: 0L
        throw TrialRun(
          Preview(
            importId = importId,
            checked = imp.l("checked") ?: 0,
            found = a.found,
            newCount = a.fresh,
            already = a.already + (imp.l("known") ?: 0).toInt(),
            notUnderstood = a.unrec,
            personal = imp.l("personal") ?: 0,
            from = times?.l("a"),
            to = times?.l("b"),
            spent = sum(TxType.DEBIT),
            earned = sum(TxType.CREDIT),
            refunds = sum(TxType.REFUND),
            leftOut = leftOut.toInt(),
            toReview = a.toReview,
          ),
        )
      }
    } catch (t: TrialRun) {
      return t.preview
    }
    error("Preview failed")
  }

  /** Saves the scan as IMPORTED payments. Never shows popups or reminders (callers don't). */
  fun commit(importId: Long, backupPath: String?): CommitResult = db.tx {
    val imp = getImport(importId) ?: error("No such scan")
    check(imp.status == "READY") { "This scan is not ready to import" }
    val a = apply(Ledger(db, clock = clock), importId)
    db.exec("DELETE FROM import_staging WHERE import_id=?", importId)
    db.exec(
      "UPDATE imports SET status='IMPORTED', imported_at=?, backup_path=?, new_count=?, already_count=?, unrec_count=? WHERE id=?",
      clock(), backupPath, a.fresh, a.already, a.unrec, importId,
    )
    CommitResult(a.fresh, a.already, a.unrec)
  }

  /**
   * Removes what an import added. Kept: payments edited by hand, payments something else also reported
   * (a live alert, a statement), and ones he deleted (so a rescan doesn't bring them back).
   */
  fun undo(importId: Long): UndoResult = db.tx {
    val imp = getImport(importId) ?: error("No such import")
    check(imp.status == "IMPORTED") { "Only a finished import can be undone" }
    val ledger = Ledger(db, clock = clock)
    ledger.releaseImport("import_id", importId)
    // messages this import filed under payments that were saved before it
    for (e in db.query(
      "SELECT e.id AS id FROM evidence e JOIN transactions t ON t.id=e.tx_id WHERE e.import_id=? AND COALESCE(t.import_id,-1)<>? AND t.deleted_at IS NULL",
      importId, importId,
    )) {
      for (j in db.query("SELECT id FROM joins WHERE evidence_id=? AND undone_at IS NULL", e.l("id"))) ledger.undoJoin(j.l("id")!!)
      db.exec("DELETE FROM evidence WHERE id=?", e.l("id"))
    }
    var removed = 0
    var kept = 0
    for (t in db.query("SELECT id, user_edited, deleted_at, stmt_import_id, merged_into FROM transactions WHERE import_id=?", importId)) {
      val id = t.l("id")!!
      val elsewhere = t["stmt_import_id"] != null ||
        db.long("SELECT COUNT(*) FROM evidence WHERE tx_id=? AND (import_id IS NULL OR import_id<>?)", id, importId)!! > 0
      if (t["deleted_at"] != null || t["merged_into"] != null) continue
      if (t.l("user_edited") == 1L) { kept++; continue }
      if (elsewhere) { db.exec("UPDATE transactions SET import_id=NULL WHERE id=?", id); kept++; continue }
      removePayment(id)
      removed++
    }
    val unrecRemoved = db.update(
      "DELETE FROM unrecognized WHERE import_id=? AND (tx_id IS NULL OR tx_id NOT IN (SELECT id FROM transactions))",
      importId,
    )
    db.exec("DELETE FROM evidence WHERE unrec_id IS NOT NULL AND unrec_id NOT IN (SELECT id FROM unrecognized) AND tx_id IS NULL")
    db.exec(
      "DELETE FROM scanned_sms WHERE import_id=? AND (tx_id IS NULL OR tx_id NOT IN (SELECT id FROM transactions)) " +
        "AND (unrec_id IS NULL OR unrec_id NOT IN (SELECT id FROM unrecognized))",
      importId,
    )
    ledger.recompute()
    db.exec("UPDATE imports SET status='UNDONE', undone_at=?, kept_count=? WHERE id=?", clock(), kept, importId)
    UndoResult(removed, kept, unrecRemoved)
  }

  /** A payment an import created and nothing else vouches for. */
  internal fun removePayment(id: Long) {
    db.exec("DELETE FROM evidence WHERE tx_id=?", id)
    db.exec("DELETE FROM pairs WHERE tx_a=? OR tx_b=?", id, id)
    db.exec("DELETE FROM flags WHERE tx_id=?", id)
    db.exec("DELETE FROM owed_payments WHERE tx_id=? OR owed_id IN (SELECT id FROM owed WHERE origin_tx_id=?)", id, id)
    db.exec("DELETE FROM owed WHERE origin_tx_id=?", id)
    db.exec("DELETE FROM transactions WHERE id=?", id)
  }

  private fun selfCategory(kind: String): Long? =
    db.one("SELECT id FROM categories WHERE kind=? AND role='SELF_TRANSFER' LIMIT 1", kind)?.l("id")

  // ------------------------------------------------------------ names

  fun effectiveKey(nameKey: String?): String? {
    if (nameKey == null) return null
    return db.one("SELECT group_key FROM name_joins WHERE member_key=?", nameKey)?.s("group_key") ?: nameKey
  }

  fun ruleCategory(nameKey: String?, kind: String): Long? {
    val k = effectiveKey(nameKey) ?: return null
    val r = db.one("SELECT category_id, skip FROM name_rules WHERE name_key=? AND kind=?", k, kind) ?: return null
    if ((r.l("skip") ?: 0) == 1L) return null
    val id = r.l("category_id") ?: return null
    // the category may have been deleted
    return db.one("SELECT id FROM categories WHERE id=? AND kind=?", id, kind)?.l("id")
  }

  /**
   * "Category once per name": fills every payment of that name (joined names included) that wasn't set by
   * hand, and saves the rule so future popups come with it selected. [skip] = "choose per payment".
   */
  fun applyNameRule(nameKey: String, kind: String, categoryId: Long?, skip: Boolean): Int = db.tx {
    val key = effectiveKey(nameKey)!!
    db.exec(
      "INSERT OR REPLACE INTO name_rules(name_key,kind,category_id,skip,updated_at) VALUES(?,?,?,?,?)",
      key, kind, if (skip) null else categoryId, if (skip) 1 else 0, clock(),
    )
    if (skip || categoryId == null) return@tx 0
    val typeSql = if (kind == "CATEGORY") "type='DEBIT'" else "type IN ('CREDIT','REFUND')"
    val eff = effKey("transactions")
    val where = "$eff=? AND $typeSql AND (category_id IS NULL OR category_by IS NULL OR category_by='RULE') AND deleted_at IS NULL AND merged_into IS NULL"
    val n = db.update("UPDATE transactions SET category_id=?, category_by='RULE', updated_at=? WHERE $where", categoryId, clock(), key)
    // a Pending payment that is now complete leaves Pending (same rule as the popup)
    db.exec(
      """UPDATE transactions SET status='DONE' WHERE status='PENDING' AND category_id=? AND $eff=? AND (
           type<>'DEBIT' OR need_want IS NOT NULL OR (SELECT skip_totals FROM categories c WHERE c.id=transactions.category_id)=1)""",
      categoryId, key,
    )
    n
  }

  data class NameCount(val key: String, val name: String, val count: Int)

  fun joinSuggestions(): List<List<Names.NameInfo>> {
    val names = db.query(
      "SELECT name_key, MAX(merchant) AS merchant, COUNT(*) AS n FROM payments WHERE name_key IS NOT NULL GROUP BY name_key",
    ).map { Names.NameInfo(it.s("name_key")!!, it.s("merchant") ?: it.s("name_key")!!, (it.l("n") ?: 0).toInt()) }
    val joined = db.query("SELECT member_key, group_key FROM name_joins").associate { it.s("member_key")!! to it.s("group_key")!! }
    // show a group by its chosen name
    val groupNames = db.query("SELECT group_key, MAX(group_name) AS g FROM name_joins GROUP BY group_key").associate { it.s("group_key")!! to it.s("g")!! }
    val dismissed = db.query("SELECT id FROM name_join_dismissed").map { it.s("id")!! }.toSet()
    return Names.suggestJoins(names, joined, dismissed).map { g -> g.map { n -> groupNames[n.key]?.let { n.copy(name = it) } ?: n } }
  }

  /** User confirmed: these names are one. [mainKey] becomes the group, shown as [groupName]. */
  fun joinNames(keys: List<String>, mainKey: String, groupName: String) = db.tx {
    val all = (keys + mainKey).distinct()
    val now = clock()
    // A category he picked for one of the names stays the rule for the joined name (the newest one, if
    // several have one). The name's own rule is left in place, for when he un-joins.
    val ruleKeys = all.flatMap { listOf(it, effectiveKey(it)!!) }.distinct()
    for (kind in listOf("CATEGORY", "SOURCE")) {
      if (db.one("SELECT 1 AS x FROM name_rules WHERE name_key=? AND kind=?", mainKey, kind) != null) continue
      ruleKeys.mapNotNull { db.one("SELECT category_id, skip, updated_at FROM name_rules WHERE name_key=? AND kind=?", it, kind) }
        .maxByOrNull { it.l("updated_at") ?: 0 }
        ?.let {
          db.exec("INSERT INTO name_rules(name_key,kind,category_id,skip,updated_at) VALUES(?,?,?,?,?)", mainKey, kind, it.l("category_id"), it.l("skip"), it.l("updated_at"))
        }
    }
    // names already in one of these groups move along
    for (k in all) db.exec("UPDATE name_joins SET group_key=?, group_name=? WHERE group_key=?", mainKey, groupName, k)
    for (k in all) db.exec("INSERT OR REPLACE INTO name_joins(member_key,group_key,group_name,created_at) VALUES(?,?,?,?)", k, mainKey, groupName, now)
  }

  /** Un-join: every name of the group stands alone again, and the same suggestion is not shown again. */
  fun unjoin(groupKey: String) = db.tx {
    val members = db.query("SELECT member_key FROM name_joins WHERE group_key=?", groupKey).map { it.s("member_key")!! }
    db.exec("DELETE FROM name_joins WHERE group_key=?", groupKey)
    if (members.size >= 2) dismissJoin(members)
  }

  fun dismissJoin(keys: List<String>) {
    db.exec("INSERT OR IGNORE INTO name_join_dismissed(id,created_at) VALUES(?,?)", Names.suggestionId(keys), clock())
  }

  // ------------------------------------------------------------ Unrecognized formats

  data class FormatRule(val action: String, val type: TxType?, val amountIndex: Int?)

  fun formatRule(formatKey: String): FormatRule? =
    db.one("SELECT action, type, amount_index FROM unrec_formats WHERE format_key=?", formatKey)?.let {
      FormatRule(it.s("action")!!, it.s("type")?.let { t -> TxType.valueOf(t) }, it.l("amount_index")?.toInt())
    }

  fun txFromFormat(text: String, sender: String?, source: String, time: Long, rule: FormatRule): ParsedTx? {
    val type = rule.type ?: return null
    val amount = Formats.amountAt(text, rule.amountIndex ?: return null) ?: return null
    val ref = TxParser.refIn(text)
    return ParsedTx(
      type = type, amountPaise = amount, merchantOrPerson = TxParser.merchantFor(text, type), accountLast4 = null, upiRef = ref,
      balanceAfterPaise = null, rawText = text, source = source, sender = sender, time = time,
      suggestedRole = if (type == TxType.REFUND) Roles.REFUND else null,
      refKind = if (ref != null) "UTR" else null,
    )
  }

  /**
   * One fix for every Unrecognized message of this format: "TX" (with which number is the amount) or "IGNORE".
   * Also saved as a rule for future messages. Returns how many messages it changed.
   */
  fun fixFormat(formatKey: String, action: String, type: TxType?, amountIndex: Int?): Int = db.tx {
    db.exec(
      "INSERT OR REPLACE INTO unrec_formats(format_key,action,type,amount_index,created_at) VALUES(?,?,?,?,?)",
      formatKey, action, type?.name, amountIndex, clock(),
    )
    if (action == "IGNORE") {
      return@tx db.update("UPDATE unrecognized SET status='DISMISSED' WHERE status='OPEN' AND format_key=?", formatKey)
    }
    val rule = FormatRule(action, type, amountIndex)
    val ledger = Ledger(db, clock = clock)
    var n = 0
    for (u in db.query("SELECT * FROM unrecognized WHERE status='OPEN' AND format_key=?", formatKey)) {
      val text = u.s("raw_text") ?: continue
      val source = u.s("source") ?: Sources.SMS
      val p = txFromFormat(text, u.s("sender"), source, u.l("received_at") ?: clock(), rule) ?: continue
      if (ledger.convertUnrecognized(u.l("id")!!, p.type, p.amountPaise, p.merchantOrPerson, byHand = false) != null) n++
    }
    n
  }

  // ------------------------------------------------------------ live pipeline helpers

  data class LiveExtras(val nameKey: String?, val bank: String, val categoryId: Long?)

  /** Name key, bank and the "category once per name" rule for a payment the live pipeline is saving. */
  fun liveExtras(p: ParsedTx): LiveExtras {
    val bank = Banks.fromSender(p.source, p.sender)
    val nameKey = Names.key(Names.clean(p.merchantOrPerson) ?: p.merchantOrPerson)
    return LiveExtras(nameKey, bank, ruleCategory(nameKey, kindFor(p.type)))
  }

  companion object {
    /** SQL for "the name this payment counts under" (joined names share one key). [t] = table or alias. */
    fun effKey(t: String) = "COALESCE((SELECT j.group_key FROM name_joins j WHERE j.member_key=$t.name_key), $t.name_key)"

    fun kindFor(type: TxType) = if (type == TxType.DEBIT) "CATEGORY" else "SOURCE"
  }
}

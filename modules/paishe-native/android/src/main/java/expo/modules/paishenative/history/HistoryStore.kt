package expo.modules.paishenative.history

import expo.modules.paishenative.logic.Banks
import expo.modules.paishenative.logic.Dedupe
import expo.modules.paishenative.logic.ExistingTx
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
data class SmsMsg(val id: Long, val address: String?, val body: String, val date: Long)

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
        "INSERT OR IGNORE INTO import_staging(import_id,sms_key,kind,raw_text,sender,bank,format_key,occurred_at) VALUES(?,?,?,?,?,?,?,?)",
        importId, key, kind, m.body, m.address, bank, fk, m.date,
      )
      return
    }
    val name = Names.clean(p.merchantOrPerson) ?: Names.unknown(bank)
    var role = p.suggestedRole
    if (role == null && OwnNames.matches(p.merchantOrPerson, own)) role = Roles.SELF_TRANSFER
    db.exec(
      "INSERT OR IGNORE INTO import_staging(import_id,sms_key,kind,type,amount_paise,merchant,merchant_raw,name_key,account_last4,upi_ref," +
        "balance_after_paise,raw_text,sender,bank,occurred_at,suggested_role) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
      importId, key, kind, p.type.name, p.amountPaise, name, p.merchantOrPerson, Names.key(name), p.accountLast4, p.upiRef,
      p.balanceAfterPaise, m.body, m.address, bank, m.date, role,
    )
  }

  fun finishScan(importId: Long) {
    db.exec("UPDATE imports SET status='READY', finished_at=? WHERE id=? AND status='SCANNING'", clock(), importId)
  }

  // ------------------------------------------------------------ plan / preview

  private data class Staged(
    val id: Long, val key: String, val type: TxType, val amount: Long, val time: Long, val ref: String?,
    val raw: String, val role: String?, val row: Map<String, Any?>,
  )

  private data class Plan(
    val fresh: List<Staged>,
    /** staged sms -> new staged item it is the same payment as (inside this scan) */
    val dupOf: Map<Staged, Staged>,
    /** staged sms -> existing transaction id */
    val already: Map<Staged, Long>,
    val unrec: List<Map<String, Any?>>,
    /** new REFUNDs that cancel a new or existing DEBIT (failed + reversed) */
    val reversedFresh: Set<Staged>,
    val reversedExisting: Set<Long>,
  )

  private fun stagedTx(importId: Long): List<Staged> =
    db.query("SELECT * FROM import_staging WHERE import_id=? AND kind='TX' ORDER BY occurred_at, id", importId).map { r ->
      Staged(
        r.l("id")!!, r.s("sms_key")!!, TxType.valueOf(r.s("type")!!), r.l("amount_paise")!!, r.l("occurred_at")!!,
        r.s("upi_ref"), r.s("raw_text")!!, r.s("suggested_role"), r,
      )
    }

  private fun toParsed(s: Staged) = ParsedTx(
    type = s.type, amountPaise = s.amount, merchantOrPerson = s.row.s("merchant_raw"), accountLast4 = s.row.s("account_last4"),
    upiRef = s.ref, balanceAfterPaise = s.row.l("balance_after_paise"), rawText = s.raw, source = Sources.SMS,
    sender = s.row.s("sender"), time = s.time, suggestedRole = s.role,
  )

  /** Same candidates as the live pipeline (Repo.dedupeCandidates). */
  private fun candidates(p: ParsedTx): List<ExistingTx> =
    db.query(
      "SELECT id,type,amount_paise,occurred_at,upi_ref,source FROM transactions WHERE " +
        "(type=? AND occurred_at BETWEEN ? AND ?) OR (upi_ref IS NOT NULL AND upi_ref=?) ORDER BY id DESC LIMIT 50",
      p.type.name, p.time - 10 * 60_000, p.time + 10 * 60_000, p.upiRef ?: "\u0000none",
    ).map { ExistingTx(it.l("id")!!, TxType.valueOf(it.s("type")!!), it.l("amount_paise")!!, it.l("occurred_at")!!, it.s("upi_ref"), it.s("source")!!) }

  /** The live receiver already saved this very SMS (same text, amount and type, within a day and a half). */
  private fun sameTextSaved(s: Staged, used: Set<Long>): Long? {
    val body = TxParser.normalize(s.raw)
    val rows = db.query(
      "SELECT id, raw_text, occurred_at FROM transactions WHERE source='SMS' AND type=? AND amount_paise=? AND occurred_at BETWEEN ? AND ?",
      s.type.name, s.amount, s.time - 36 * 3600_000L, s.time + 36 * 3600_000L,
    )
    // the closest one in time, and each saved payment matches one old SMS at most
    return rows.filter { it.l("id")!! !in used && TxParser.normalize(it.s("raw_text") ?: "").contains(body) }
      .minByOrNull { kotlin.math.abs(it.l("occurred_at")!! - s.time) }?.l("id")
  }

  private fun plan(importId: Long): Plan {
    val fresh = mutableListOf<Staged>()
    val dupOf = LinkedHashMap<Staged, Staged>()
    val already = LinkedHashMap<Staged, Long>()
    for (s in stagedTx(importId)) {
      if (db.one("SELECT 1 AS x FROM scanned_sms WHERE sms_key=?", s.key) != null) {
        already[s] = -1
        continue
      }
      val p = toParsed(s)
      val existing = Dedupe.findDuplicate(p, candidates(p)) ?: sameTextSaved(s, already.values.toSet())
      if (existing != null) {
        already[s] = existing
        continue
      }
      // two SMS about the same payment inside this scan (same ref + type)
      val twin = if (s.ref != null) fresh.firstOrNull { it.ref == s.ref && it.type == s.type } else null
      if (twin != null) {
        dupOf[s] = twin
        continue
      }
      fresh.add(s)
    }
    val reversedFresh = mutableSetOf<Staged>()
    val reversedExisting = mutableSetOf<Long>()
    for (r in fresh.filter { it.type == TxType.REFUND && it.ref != null }) {
      val debit = fresh.firstOrNull { it.type == TxType.DEBIT && it.ref == r.ref && it.amount == r.amount && it !in reversedFresh }
      if (debit != null) {
        reversedFresh.add(debit)
        reversedFresh.add(r)
        continue
      }
      val ex = db.one(
        "SELECT id FROM transactions WHERE type='DEBIT' AND upi_ref=? AND amount_paise=? LIMIT 1", r.ref, r.amount,
      )?.l("id")
      if (ex != null) {
        reversedExisting.add(ex)
        reversedFresh.add(r)
      }
    }
    val unrec = db.query(
      "SELECT * FROM import_staging s WHERE import_id=? AND kind='UNREC' AND NOT EXISTS (SELECT 1 FROM scanned_sms k WHERE k.sms_key=s.sms_key) ORDER BY occurred_at, id",
      importId,
    )
    return Plan(fresh, dupOf, already, unrec, reversedFresh, reversedExisting)
  }

  /** What the Import button would do. Totals leave out self transfers and failed + reversed payments. */
  fun preview(importId: Long): Preview {
    val imp = db.one("SELECT * FROM imports WHERE id=?", importId) ?: error("No such scan")
    val p = plan(importId)
    var spent = 0L
    var earned = 0L
    var refunds = 0L
    var leftOut = 0
    for (s in p.fresh) {
      if (s.role == Roles.SELF_TRANSFER || s in p.reversedFresh) {
        leftOut++
        continue
      }
      when (s.type) {
        TxType.DEBIT -> spent += s.amount
        TxType.CREDIT -> earned += s.amount
        TxType.REFUND -> refunds += s.amount
      }
    }
    val times = p.fresh.map { it.time } + p.already.keys.map { it.time } + p.dupOf.keys.map { it.time }
    return Preview(
      importId = importId,
      checked = imp.l("checked") ?: 0,
      found = p.fresh.size + p.already.size + p.dupOf.size,
      newCount = p.fresh.size,
      already = p.already.size + p.dupOf.size + (imp.l("known") ?: 0).toInt(),
      notUnderstood = p.unrec.size,
      personal = imp.l("personal") ?: 0,
      from = times.minOrNull(),
      to = times.maxOrNull(),
      spent = spent,
      earned = earned,
      refunds = refunds,
      leftOut = leftOut,
    )
  }

  // ------------------------------------------------------------ import

  private fun selfCategory(kind: String): Long? =
    db.one("SELECT id FROM categories WHERE kind=? AND role='SELF_TRANSFER' LIMIT 1", kind)?.l("id")

  /** Saves the scan as IMPORTED payments. Never shows popups or reminders (callers don't). */
  fun commit(importId: Long, backupPath: String?): CommitResult = db.tx {
    val imp = getImport(importId) ?: error("No such scan")
    check(imp.status == "READY") { "This scan is not ready to import" }
    val p = plan(importId)
    val now = clock()
    val ids = HashMap<Staged, Long>()
    for (s in p.fresh) {
      val r = s.row
      val kind = kindFor(s.type)
      val nameKey = r.s("name_key")
      var catId: Long? = null
      if (s.role == Roles.SELF_TRANSFER) catId = selfCategory(kind)
      if (catId == null) catId = ruleCategory(nameKey, kind)
      val id = db.insert(
        "INSERT INTO transactions(type,amount_paise,merchant,account_last4,upi_ref,balance_after_paise,raw_text,source,sender," +
          "occurred_at,created_at,updated_at,category_id,status,suggested_role,reminded,merchant_raw,name_key,bank,import_id,sms_key," +
          "user_edited,category_by,out_of_totals) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,'IMPORTED',?,1,?,?,?,?,?,0,?,?)",
        s.type.name, s.amount, r.s("merchant"), r.s("account_last4"), s.ref, r.l("balance_after_paise"), s.raw, Sources.SMS,
        r.s("sender"), s.time, now, now, catId, s.role, r.s("merchant_raw"), nameKey, r.s("bank"), importId, s.key,
        if (catId != null) "RULE" else null, if (s in p.reversedFresh) "REVERSED" else null,
      )
      ids[s] = id
      db.exec("INSERT OR IGNORE INTO scanned_sms(sms_key,import_id,kind,tx_id,created_at) VALUES(?,?,'TX',?,?)", s.key, importId, id, now)
    }
    for ((s, twin) in p.dupOf) {
      val id = ids[twin]!!
      db.exec("UPDATE transactions SET raw_text = raw_text || ? WHERE id=?", "\n---\n" + s.raw, id)
      db.exec("INSERT OR IGNORE INTO scanned_sms(sms_key,import_id,kind,tx_id,created_at) VALUES(?,?,'DUP',?,?)", s.key, importId, id, now)
    }
    for ((s, existing) in p.already) {
      if (existing < 0) continue
      db.exec("INSERT OR IGNORE INTO scanned_sms(sms_key,import_id,kind,tx_id,created_at) VALUES(?,?,'KNOWN',?,?)", s.key, importId, existing, now)
    }
    for (id in p.reversedExisting) db.exec("UPDATE transactions SET out_of_totals='REVERSED' WHERE id=?", id)
    for (u in p.unrec) {
      val uid = db.insert(
        "INSERT INTO unrecognized(raw_text,sender,source,received_at,status,import_id,sms_key,format_key,bank) VALUES(?,?,?,?,'OPEN',?,?,?,?)",
        u.s("raw_text"), u.s("sender"), Sources.SMS, u.l("occurred_at"), importId, u.s("sms_key"), u.s("format_key"), u.s("bank"),
      )
      db.exec("INSERT OR IGNORE INTO scanned_sms(sms_key,import_id,kind,unrec_id,created_at) VALUES(?,?,'UNREC',?,?)", u.s("sms_key"), importId, uid, now)
    }
    db.exec("DELETE FROM import_staging WHERE import_id=?", importId)
    val already = p.already.size + p.dupOf.size
    db.exec(
      "UPDATE imports SET status='IMPORTED', imported_at=?, backup_path=?, new_count=?, already_count=?, unrec_count=? WHERE id=?",
      now, backupPath, p.fresh.size, already, p.unrec.size, importId,
    )
    CommitResult(p.fresh.size, already, p.unrec.size)
  }

  /** Removes what an import added, except payments edited by hand. */
  fun undo(importId: Long): UndoResult = db.tx {
    val imp = getImport(importId) ?: error("No such import")
    check(imp.status == "IMPORTED") { "Only a finished import can be undone" }
    val removed = db.update("DELETE FROM transactions WHERE import_id=? AND user_edited=0", importId)
    val kept = db.long("SELECT COUNT(*) FROM transactions WHERE import_id=?", importId)?.toInt() ?: 0
    val unrecRemoved = db.update(
      "DELETE FROM unrecognized WHERE import_id=? AND (tx_id IS NULL OR tx_id NOT IN (SELECT id FROM transactions))",
      importId,
    )
    db.exec(
      "DELETE FROM scanned_sms WHERE import_id=? AND NOT (tx_id IS NOT NULL AND kind IN ('TX','DUP') AND tx_id IN (SELECT id FROM transactions WHERE import_id=?))",
      importId, importId,
    )
    // a "reversed" pair whose other half is gone counts again
    db.exec(
      """UPDATE transactions SET out_of_totals=NULL WHERE out_of_totals='REVERSED' AND NOT EXISTS (
           SELECT 1 FROM transactions o WHERE o.id<>transactions.id AND o.upi_ref=transactions.upi_ref
           AND o.amount_paise=transactions.amount_paise AND o.out_of_totals='REVERSED')""",
    )
    db.exec("UPDATE imports SET status='UNDONE', undone_at=?, kept_count=? WHERE id=?", clock(), kept, importId)
    UndoResult(removed, kept, unrecRemoved)
  }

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
    val where = "$eff=? AND $typeSql AND (category_by IS NULL OR category_by='RULE')"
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
      "SELECT name_key, MAX(merchant) AS merchant, COUNT(*) AS n FROM transactions WHERE name_key IS NOT NULL GROUP BY name_key",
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
    return ParsedTx(
      type = type, amountPaise = amount, merchantOrPerson = TxParser.merchantFor(text, type), accountLast4 = null, upiRef = null,
      balanceAfterPaise = null, rawText = text, source = source, sender = sender, time = time,
      suggestedRole = if (type == TxType.REFUND) Roles.REFUND else null,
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
    val now = clock()
    var n = 0
    for (u in db.query("SELECT * FROM unrecognized WHERE status='OPEN' AND format_key=?", formatKey)) {
      val text = u.s("raw_text") ?: continue
      val source = u.s("source") ?: Sources.SMS
      val p = txFromFormat(text, u.s("sender"), source, u.l("received_at") ?: now, rule) ?: continue
      val importId = u.l("import_id")
      val bank = u.s("bank") ?: Banks.fromSender(source, u.s("sender"))
      val name = Names.clean(p.merchantOrPerson) ?: if (importId != null) Names.unknown(bank) else null
      val nameKey = Names.key(name)
      val catId = ruleCategory(nameKey, kindFor(p.type))
      val txId = db.insert(
        "INSERT INTO transactions(type,amount_paise,merchant,raw_text,source,sender,occurred_at,created_at,updated_at,category_id,status," +
          "suggested_role,reminded,merchant_raw,name_key,bank,import_id,sms_key,category_by) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,1,?,?,?,?,?,?)",
        p.type.name, p.amountPaise, name, text, source, u.s("sender"), p.time, now, now, catId,
        if (importId != null) "IMPORTED" else "PENDING", p.suggestedRole, p.merchantOrPerson, nameKey, bank, importId, u.s("sms_key"),
        if (catId != null) "RULE" else null,
      )
      db.exec("UPDATE unrecognized SET status='CONVERTED', tx_id=? WHERE id=?", txId, u.l("id"))
      db.exec("UPDATE scanned_sms SET kind='TX', tx_id=? WHERE unrec_id=?", txId, u.l("id"))
      n++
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

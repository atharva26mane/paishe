package expo.modules.paishenative.history

import expo.modules.paishenative.ledger.Migration4
import expo.modules.paishenative.logic.Banks
import expo.modules.paishenative.logic.Formats
import expo.modules.paishenative.logic.Names

/**
 * The database schema. Runs natively on first open (PaisheDb), and in JVM tests on sqlite-jdbc.
 * Version 4 (evidence): every alert is kept on its own, payments can be joined and un-joined, deleted
 * payments are remembered, and possible duplicates wait for his answer.
 * Version 2 (SMS history scan): status IMPORTED, name/bank columns, import tables, name joins and rules,
 * Unrecognized formats.
 */
object Schema {
  const val VERSION = 4

  fun migrate(db: SqlDb, from: Int, to: Int) {
    var v = from
    while (v < to) {
      when (v) {
        0 -> v1(db)
        1 -> v2(db)
        2 -> v3(db)
        3 -> v4(db)
      }
      v++
    }
  }

  fun v1(db: SqlDb) {
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS categories (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        kind TEXT NOT NULL CHECK (kind IN ('CATEGORY','SOURCE')),
        name TEXT NOT NULL COLLATE NOCASE,
        sort_order INTEGER NOT NULL DEFAULT 0,
        skip_totals INTEGER NOT NULL DEFAULT 0,
        role TEXT,
        UNIQUE (kind, name)
      )
      """.trimIndent(),
    )
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS transactions (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        type TEXT NOT NULL CHECK (type IN ('DEBIT','CREDIT','REFUND')),
        amount_paise INTEGER NOT NULL,
        merchant TEXT,
        account_last4 TEXT,
        upi_ref TEXT,
        balance_after_paise INTEGER,
        raw_text TEXT,
        source TEXT NOT NULL,
        sender TEXT,
        occurred_at INTEGER NOT NULL,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL,
        category_id INTEGER,
        need_want TEXT CHECK (need_want IS NULL OR need_want IN ('NEED','WANT')),
        note TEXT,
        status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','DONE')),
        suggested_role TEXT,
        reminded INTEGER NOT NULL DEFAULT 0
      )
      """.trimIndent(),
    )
    db.exec("CREATE INDEX IF NOT EXISTS idx_tx_time ON transactions(occurred_at)")
    db.exec("CREATE INDEX IF NOT EXISTS idx_tx_status ON transactions(status)")
    db.exec("CREATE INDEX IF NOT EXISTS idx_tx_ref ON transactions(upi_ref)")
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS owed (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        direction TEXT NOT NULL CHECK (direction IN ('THEY_OWE','I_OWE')),
        friend TEXT NOT NULL COLLATE NOCASE,
        amount_paise INTEGER NOT NULL,
        paid_paise INTEGER NOT NULL DEFAULT 0,
        note TEXT,
        created_at INTEGER NOT NULL,
        settled_at INTEGER,
        origin_tx_id INTEGER
      )
      """.trimIndent(),
    )
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS owed_payments (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        owed_id INTEGER NOT NULL,
        tx_id INTEGER,
        amount_paise INTEGER NOT NULL,
        created_at INTEGER NOT NULL
      )
      """.trimIndent(),
    )
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS unrecognized (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        raw_text TEXT NOT NULL,
        sender TEXT,
        source TEXT NOT NULL,
        received_at INTEGER NOT NULL,
        status TEXT NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','DISMISSED','CONVERTED')),
        tx_id INTEGER
      )
      """.trimIndent(),
    )
    db.exec("CREATE TABLE IF NOT EXISTS seen_messages (hash TEXT PRIMARY KEY, seen_at INTEGER NOT NULL)")
    db.exec("CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT)")
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS reports (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        period_from TEXT,
        period_to TEXT,
        pasted_at INTEGER NOT NULL,
        raw_text TEXT,
        data_json TEXT NOT NULL
      )
      """.trimIndent(),
    )

    // Starter debit categories (plan list + "Cash withdrawal" + "Self transfer / Card bill")
    val cats = listOf(
      "Food" to null, "Groceries" to null, "Travel" to null, "PG/Rent" to null, "Bills & Recharge" to null,
      "Shopping" to null, "Health" to null, "Entertainment" to null, "Subscriptions" to null, "Education" to null,
      "Gifts" to null, "Sent to friend" to "SENT_TO_FRIEND", "Cash withdrawal" to "CASH",
      "Self transfer / Card bill" to "SELF_TRANSFER", "Other" to null,
    )
    cats.forEachIndexed { i, (name, role) ->
      db.exec(
        "INSERT OR IGNORE INTO categories(kind,name,sort_order,skip_totals,role) VALUES('CATEGORY',?,?,?,?)",
        name, i, if (role == "SELF_TRANSFER") 1 else 0, role,
      )
    }
    val sources = listOf(
      "Salary" to "SALARY", "Refund" to "REFUND", "Friend paid back" to "FRIEND_PAID_BACK", "Cashback" to "CASHBACK",
      "Self transfer / Card bill" to "SELF_TRANSFER", "Other income" to null,
    )
    sources.forEachIndexed { i, (name, role) ->
      db.exec(
        "INSERT OR IGNORE INTO categories(kind,name,sort_order,skip_totals,role) VALUES('SOURCE',?,?,?,?)",
        name, i, if (role == "SELF_TRANSFER") 1 else 0, role,
      )
    }
    val defaults = mapOf(
      "watched_packages" to """["com.google.android.apps.nbu.paisa.user","com.phonepe.app","com.whatsapp"]""",
      "reminder_minutes" to "30",
      "theme" to "system",
      "lock_enabled" to "0",
      "own_names" to "[]",
    )
    defaults.forEach { (k, v) -> db.exec("INSERT OR IGNORE INTO settings(key,value) VALUES(?,?)", k, v) }
  }

  /** Old transaction columns, copied as they are when the table is rebuilt. */
  private const val V1_TX_COLS =
    "id,type,amount_paise,merchant,account_last4,upi_ref,balance_after_paise,raw_text,source,sender," +
      "occurred_at,created_at,updated_at,category_id,need_want,note,status,suggested_role,reminded"

  fun v2(db: SqlDb) {
    // SQLite can't change a CHECK, so the table is rebuilt to allow status IMPORTED.
    db.exec(
      """
      CREATE TABLE transactions_v2 (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        type TEXT NOT NULL CHECK (type IN ('DEBIT','CREDIT','REFUND')),
        amount_paise INTEGER NOT NULL,
        merchant TEXT,
        account_last4 TEXT,
        upi_ref TEXT,
        balance_after_paise INTEGER,
        raw_text TEXT,
        source TEXT NOT NULL,
        sender TEXT,
        occurred_at INTEGER NOT NULL,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL,
        category_id INTEGER,
        need_want TEXT CHECK (need_want IS NULL OR need_want IN ('NEED','WANT')),
        note TEXT,
        status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','DONE','IMPORTED')),
        suggested_role TEXT,
        reminded INTEGER NOT NULL DEFAULT 0,
        merchant_raw TEXT,
        name_key TEXT,
        bank TEXT,
        import_id INTEGER,
        sms_key TEXT,
        user_edited INTEGER NOT NULL DEFAULT 0,
        category_by TEXT,
        out_of_totals TEXT
      )
      """.trimIndent(),
    )
    db.exec("INSERT INTO transactions_v2($V1_TX_COLS) SELECT $V1_TX_COLS FROM transactions")
    db.exec("DROP TABLE transactions")
    db.exec("ALTER TABLE transactions_v2 RENAME TO transactions")
    db.exec("CREATE INDEX IF NOT EXISTS idx_tx_time ON transactions(occurred_at)")
    db.exec("CREATE INDEX IF NOT EXISTS idx_tx_status ON transactions(status)")
    db.exec("CREATE INDEX IF NOT EXISTS idx_tx_ref ON transactions(upi_ref)")
    db.exec("CREATE INDEX IF NOT EXISTS idx_tx_name ON transactions(name_key)")
    db.exec("CREATE INDEX IF NOT EXISTS idx_tx_import ON transactions(import_id)")
    db.exec("CREATE INDEX IF NOT EXISTS idx_tx_sms ON transactions(sms_key)")

    db.exec("ALTER TABLE unrecognized ADD COLUMN import_id INTEGER")
    db.exec("ALTER TABLE unrecognized ADD COLUMN sms_key TEXT")
    db.exec("ALTER TABLE unrecognized ADD COLUMN format_key TEXT")
    db.exec("ALTER TABLE unrecognized ADD COLUMN bank TEXT")
    db.exec("CREATE INDEX IF NOT EXISTS idx_unrec_format ON unrecognized(format_key)")

    db.exec(
      """
      CREATE TABLE IF NOT EXISTS imports (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        status TEXT NOT NULL CHECK (status IN ('SCANNING','READY','IMPORTED','CANCELLED','UNDONE')),
        started_at INTEGER NOT NULL,
        finished_at INTEGER,
        imported_at INTEGER,
        undone_at INTEGER,
        total_estimate INTEGER NOT NULL DEFAULT 0,
        cursor_date INTEGER NOT NULL DEFAULT -1,
        cursor_id INTEGER NOT NULL DEFAULT -1,
        checked INTEGER NOT NULL DEFAULT 0,
        personal INTEGER NOT NULL DEFAULT 0,
        ignored INTEGER NOT NULL DEFAULT 0,
        known INTEGER NOT NULL DEFAULT 0,
        new_count INTEGER NOT NULL DEFAULT 0,
        already_count INTEGER NOT NULL DEFAULT 0,
        unrec_count INTEGER NOT NULL DEFAULT 0,
        kept_count INTEGER NOT NULL DEFAULT 0,
        backup_path TEXT,
        error TEXT
      )
      """.trimIndent(),
    )
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS import_staging (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        import_id INTEGER NOT NULL,
        sms_key TEXT NOT NULL,
        kind TEXT NOT NULL CHECK (kind IN ('TX','UNREC')),
        type TEXT,
        amount_paise INTEGER,
        merchant TEXT,
        merchant_raw TEXT,
        name_key TEXT,
        account_last4 TEXT,
        upi_ref TEXT,
        balance_after_paise INTEGER,
        raw_text TEXT NOT NULL,
        sender TEXT,
        bank TEXT,
        format_key TEXT,
        occurred_at INTEGER NOT NULL,
        suggested_role TEXT,
        UNIQUE (import_id, sms_key)
      )
      """.trimIndent(),
    )
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS scanned_sms (
        sms_key TEXT PRIMARY KEY,
        import_id INTEGER,
        kind TEXT NOT NULL,
        tx_id INTEGER,
        unrec_id INTEGER,
        created_at INTEGER NOT NULL
      )
      """.trimIndent(),
    )
    db.exec(
      "CREATE TABLE IF NOT EXISTS name_joins (member_key TEXT PRIMARY KEY, group_key TEXT NOT NULL, group_name TEXT NOT NULL, created_at INTEGER NOT NULL)",
    )
    db.exec("CREATE TABLE IF NOT EXISTS name_join_dismissed (id TEXT PRIMARY KEY, created_at INTEGER NOT NULL)")
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS name_rules (
        name_key TEXT NOT NULL,
        kind TEXT NOT NULL CHECK (kind IN ('CATEGORY','SOURCE')),
        category_id INTEGER,
        skip INTEGER NOT NULL DEFAULT 0,
        updated_at INTEGER NOT NULL,
        PRIMARY KEY (name_key, kind)
      )
      """.trimIndent(),
    )
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS unrec_formats (
        format_key TEXT PRIMARY KEY,
        action TEXT NOT NULL CHECK (action IN ('TX','IGNORE')),
        type TEXT,
        amount_index INTEGER,
        created_at INTEGER NOT NULL
      )
      """.trimIndent(),
    )

    // Fill the new columns for what is already saved (nothing the user typed changes).
    for (r in db.query("SELECT id, merchant, source, sender, category_id FROM transactions")) {
      val bank = Banks.fromSender(r.s("source") ?: "SMS", r.s("sender"))
      val key = Names.key(Names.clean(r.s("merchant")) ?: r.s("merchant"))
      db.exec(
        "UPDATE transactions SET bank=?, name_key=?, category_by=? WHERE id=?",
        bank, key, if (r["category_id"] != null) "HAND" else null, r.l("id"),
      )
    }
    for (r in db.query("SELECT id, raw_text, source, sender FROM unrecognized")) {
      val bank = Banks.fromSender(r.s("source") ?: "SMS", r.s("sender"))
      db.exec("UPDATE unrecognized SET bank=?, format_key=? WHERE id=?", bank, Formats.key(bank, r.s("raw_text") ?: ""), r.l("id"))
    }
  }

  /**
   * Version 3 (PhonePe / Google Pay statement import): the app's transaction id, which statement import
   * added a payment, and what an import filled into payments that were already there (so Undo can put it back).
   * Separate from the SMS scan's imports table so the two never mix.
   */
  fun v3(db: SqlDb) {
    db.exec("ALTER TABLE transactions ADD COLUMN txn_id TEXT")
    db.exec("ALTER TABLE transactions ADD COLUMN stmt_import_id INTEGER")
    db.exec("CREATE INDEX IF NOT EXISTS idx_tx_txn ON transactions(txn_id)")
    db.exec("CREATE INDEX IF NOT EXISTS idx_tx_stmt ON transactions(stmt_import_id)")
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS statement_imports (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        app TEXT NOT NULL,
        status TEXT NOT NULL CHECK (status IN ('IMPORTED','UNDONE')),
        imported_at INTEGER NOT NULL,
        undone_at INTEGER,
        from_time INTEGER,
        to_time INTEGER,
        found INTEGER NOT NULL DEFAULT 0,
        new_count INTEGER NOT NULL DEFAULT 0,
        already_count INTEGER NOT NULL DEFAULT 0,
        filled_count INTEGER NOT NULL DEFAULT 0,
        possible_added INTEGER NOT NULL DEFAULT 0,
        possible_skipped INTEGER NOT NULL DEFAULT 0,
        failed_count INTEGER NOT NULL DEFAULT 0,
        unrec_count INTEGER NOT NULL DEFAULT 0,
        kept_count INTEGER NOT NULL DEFAULT 0,
        backup_path TEXT
      )
      """.trimIndent(),
    )
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS statement_fills (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        import_id INTEGER NOT NULL,
        tx_id INTEGER NOT NULL,
        field TEXT NOT NULL,
        old_value TEXT,
        new_value TEXT
      )
      """.trimIndent(),
    )
  }

  /**
   * Version 4. One row per alert in [evidence]; transactions are never hard-deleted by the user
   * (deleted_at) or by a join (merged_into), so a late alert can't bring one back and a join can be
   * undone. Reads go through the "payments" view, which hides both.
   */
  fun v4(db: SqlDb) {
    db.exec("ALTER TABLE transactions ADD COLUMN deleted_at INTEGER")
    db.exec("ALTER TABLE transactions ADD COLUMN merged_into INTEGER")
    // 1 = not counted until he answers a question about it (possible duplicate, unknown sender)
    db.exec("ALTER TABLE transactions ADD COLUMN held INTEGER NOT NULL DEFAULT 0")
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS evidence (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        tx_id INTEGER,
        source_key TEXT NOT NULL,
        source TEXT NOT NULL,
        sender TEXT,
        raw_text TEXT,
        text_hash TEXT,
        received_at INTEGER NOT NULL,
        sent_at INTEGER,
        msg_date INTEGER,
        post_key TEXT,
        type TEXT,
        amount_paise INTEGER,
        name TEXT,
        account_last4 TEXT,
        upi_ref TEXT,
        app_txn_id TEXT,
        decision TEXT NOT NULL,
        reason TEXT,
        unrec_id INTEGER,
        import_id INTEGER,
        stmt_import_id INTEGER,
        created_at INTEGER NOT NULL
      )
      """.trimIndent(),
    )
    for (col in listOf("tx_id", "text_hash", "upi_ref", "app_txn_id", "post_key", "decision", "unrec_id")) {
      db.exec("CREATE INDEX IF NOT EXISTS idx_ev_$col ON evidence($col)")
    }
    db.exec("CREATE INDEX IF NOT EXISTS idx_ev_amount ON evidence(amount_paise, received_at)")
    db.exec("CREATE INDEX IF NOT EXISTS idx_tx_merged ON transactions(merged_into)")
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS pairs (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        tx_a INTEGER NOT NULL,
        tx_b INTEGER NOT NULL,
        status TEXT NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','SAME','DIFFERENT','CLOSED')),
        repost INTEGER NOT NULL DEFAULT 0,
        created_at INTEGER NOT NULL,
        decided_at INTEGER,
        UNIQUE (tx_a, tx_b)
      )
      """.trimIndent(),
    )
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS flags (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        tx_id INTEGER NOT NULL,
        kind TEXT NOT NULL,
        detail TEXT,
        status TEXT NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','DONE')),
        created_at INTEGER NOT NULL,
        UNIQUE (tx_id, kind)
      )
      """.trimIndent(),
    )
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS joins (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        keep_id INTEGER NOT NULL,
        drop_id INTEGER,
        evidence_id INTEGER,
        how TEXT NOT NULL,
        created_at INTEGER NOT NULL,
        undone_at INTEGER
      )
      """.trimIndent(),
    )
    db.exec("CREATE INDEX IF NOT EXISTS idx_pairs_b ON pairs(tx_b)")
    db.exec("CREATE INDEX IF NOT EXISTS idx_pairs_status ON pairs(status)")
    // what a join changed, so undo can put every value back (old/new keep their SQLite types)
    db.exec(
      """
      CREATE TABLE IF NOT EXISTS join_changes (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        join_id INTEGER NOT NULL,
        tbl TEXT NOT NULL,
        row_id INTEGER NOT NULL,
        op TEXT NOT NULL CHECK (op IN ('SET','DEL')),
        col TEXT NOT NULL,
        old_value,
        new_value
      )
      """.trimIndent(),
    )
    db.exec("CREATE INDEX IF NOT EXISTS idx_join_changes ON join_changes(join_id)")
    db.exec("ALTER TABLE import_staging ADD COLUMN sent_at INTEGER")
    db.exec("CREATE VIEW IF NOT EXISTS payments AS SELECT * FROM transactions WHERE deleted_at IS NULL AND merged_into IS NULL")
    Migration4.run(db)
  }
}

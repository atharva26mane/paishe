import PaisheNative from './native';

/** Tables and the only columns allowed in a backup (a backup file can't inject other SQL). */
export const BACKUP_TABLES: Record<string, string[]> = {
  categories: ['id', 'kind', 'name', 'sort_order', 'skip_totals', 'role'],
  transactions: [
    'id', 'type', 'amount_paise', 'merchant', 'account_last4', 'upi_ref', 'balance_after_paise', 'raw_text', 'source',
    'sender', 'occurred_at', 'created_at', 'updated_at', 'category_id', 'need_want', 'note', 'status', 'suggested_role', 'reminded',
    'merchant_raw', 'name_key', 'bank', 'import_id', 'sms_key', 'user_edited', 'category_by', 'out_of_totals',
    // statement import (schema 3)
    'txn_id', 'stmt_import_id',
    // alerts kept on their own (schema 4)
    'deleted_at', 'merged_into', 'held',
  ],
  owed: ['id', 'direction', 'friend', 'amount_paise', 'paid_paise', 'note', 'created_at', 'settled_at', 'origin_tx_id'],
  owed_payments: ['id', 'owed_id', 'tx_id', 'amount_paise', 'created_at'],
  unrecognized: ['id', 'raw_text', 'sender', 'source', 'received_at', 'status', 'tx_id', 'import_id', 'sms_key', 'format_key', 'bank'],
  settings: ['key', 'value'],
  reports: ['id', 'period_from', 'period_to', 'pasted_at', 'raw_text', 'data_json'],
  // SMS history scan (schema 2)
  imports: [
    'id', 'status', 'started_at', 'finished_at', 'imported_at', 'undone_at', 'total_estimate', 'cursor_date', 'cursor_id', 'checked',
    'personal', 'ignored', 'known', 'new_count', 'already_count', 'unrec_count', 'kept_count', 'backup_path', 'error',
  ],
  // rowid: a join remembers which of these rows it moved by that hidden number
  scanned_sms: ['rowid', 'sms_key', 'import_id', 'kind', 'tx_id', 'unrec_id', 'created_at'],
  name_joins: ['member_key', 'group_key', 'group_name', 'created_at'],
  name_join_dismissed: ['id', 'created_at'],
  name_rules: ['name_key', 'kind', 'category_id', 'skip', 'updated_at'],
  unrec_formats: ['format_key', 'action', 'type', 'amount_index', 'created_at'],
  // PhonePe / Google Pay statement import (schema 3)
  statement_imports: [
    'id', 'app', 'status', 'imported_at', 'undone_at', 'from_time', 'to_time', 'found', 'new_count', 'already_count', 'filled_count',
    'possible_added', 'possible_skipped', 'failed_count', 'unrec_count', 'kept_count', 'backup_path',
  ],
  statement_fills: ['id', 'import_id', 'tx_id', 'field', 'old_value', 'new_value'],
  // every alert, "Same payment?" answers and joins (schema 4)
  evidence: [
    'id', 'tx_id', 'source_key', 'source', 'sender', 'raw_text', 'text_hash', 'received_at', 'sent_at', 'msg_date', 'post_key', 'type',
    'amount_paise', 'name', 'account_last4', 'upi_ref', 'app_txn_id', 'decision', 'reason', 'unrec_id', 'import_id', 'stmt_import_id', 'created_at',
  ],
  pairs: ['id', 'tx_a', 'tx_b', 'status', 'repost', 'created_at', 'decided_at'],
  flags: ['id', 'tx_id', 'kind', 'detail', 'status', 'created_at'],
  joins: ['id', 'keep_id', 'drop_id', 'evidence_id', 'how', 'created_at', 'undone_at'],
  join_changes: ['id', 'join_id', 'tbl', 'row_id', 'op', 'col', 'old_value', 'new_value'],
};

/** The schema version a table came with. An older backup doesn't have it, and doesn't need it. */
const SINCE: Record<string, number> = {
  imports: 2, scanned_sms: 2, name_joins: 2, name_join_dismissed: 2, name_rules: 2, unrec_formats: 2,
  statement_imports: 3, statement_fills: 3,
  evidence: 4, pairs: 4, flags: 4, joins: 4, join_changes: 4,
};

function tablesOf(schemaVersion: number): string[] {
  return Object.keys(BACKUP_TABLES).filter((t) => (SINCE[t] ?? 1) <= schemaVersion);
}

export type Backup = {
  app: 'paishe';
  kind: 'backup';
  schemaVersion: number;
  exportedAt: string;
  tables: Record<string, Record<string, unknown>[]>;
  /** The highest number each table ever used, so a number is never handed out twice. */
  sequences?: Record<string, number>;
};

/** Everything, read at one moment: a payment saved meanwhile is in it completely or not at all. */
export async function buildBackup(): Promise<Backup> {
  const names = Object.keys(BACKUP_TABLES);
  const sets = await PaisheNative.dbSnapshot([...names.map((t) => `SELECT ${BACKUP_TABLES[t].join(',')} FROM ${t}`), 'SELECT name, seq FROM sqlite_sequence']);
  const tables: Record<string, Record<string, unknown>[]> = {};
  names.forEach((t, i) => (tables[t] = sets[i]));
  const sequences: Record<string, number> = {};
  for (const r of sets[names.length]) if (String(r.name) in BACKUP_TABLES) sequences[String(r.name)] = Number(r.seq);
  return { app: 'paishe', kind: 'backup', schemaVersion: PaisheNative.schemaVersion(), exportedAt: new Date().toISOString(), tables, sequences };
}

export function backupFileName(d = new Date()) {
  const p = (n: number) => String(n).padStart(2, '0');
  return `paishe-backup-${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}.json`;
}

export type BackupSummary = { transactions: number; from: number | null; to: number | null; schemaVersion: number };

/** Checks a backup file. Throws a plain-language error if it isn't a Paishe backup. */
export function readBackup(text: string, currentSchema: number): { backup: Backup; summary: BackupSummary } {
  let b: Backup;
  try {
    b = JSON.parse(text);
  } catch {
    throw new Error('This file is not a Paishe backup (not valid JSON).');
  }
  if (!b || b.app !== 'paishe' || b.kind !== 'backup' || typeof b.tables !== 'object' || !b.tables) throw new Error('This file is not a Paishe backup.');
  if (typeof b.schemaVersion !== 'number' || b.schemaVersion > currentSchema)
    throw new Error('This backup is from a newer Paishe. Update the app first.');
  const txs = b.tables.transactions;
  if (!Array.isArray(txs)) throw new Error('This backup is damaged: the payments are missing from it.');
  const times = txs.map((t) => Number(t.occurred_at)).filter((n) => Number.isFinite(n));
  return {
    backup: b,
    summary: {
      transactions: txs.length,
      from: times.length ? Math.min(...times) : null,
      to: times.length ? Math.max(...times) : null,
      schemaVersion: b.schemaVersion,
    },
  };
}

/** Throws if part of the backup is missing. Restoring it would lose that part. */
export function assertComplete(b: Backup) {
  const missing = tablesOf(b.schemaVersion).filter((t) => !Array.isArray(b.tables[t]));
  if (missing.length) throw new Error(`This backup is damaged: parts of it are missing (${missing.join(', ')}). Nothing was changed.`);
}

/**
 * The backup as SQL. The native side runs it in an empty database of the backup's own version (see
 * Restore.kt), never on the saved data.
 */
export function restoreStatements(b: Backup): { sql: string; args: unknown[] }[] {
  const out: { sql: string; args: unknown[] }[] = [];
  const names = tablesOf(b.schemaVersion);
  for (const t of names) out.push({ sql: `DELETE FROM ${t}`, args: [] });
  for (const t of names) {
    const rows = Array.isArray(b.tables[t]) ? b.tables[t] : [];
    for (const row of rows) {
      const cols = BACKUP_TABLES[t].filter((c) => Object.prototype.hasOwnProperty.call(row, c));
      if (!cols.length) continue;
      out.push({
        sql: `INSERT INTO ${t}(${cols.join(',')}) VALUES(${cols.map(() => '?').join(',')})`,
        args: cols.map((c) => row[c] ?? null),
      });
    }
  }
  for (const [t, seq] of Object.entries(b.sequences ?? {})) {
    if (!names.includes(t) || !Number.isSafeInteger(seq)) continue;
    out.push({ sql: 'UPDATE sqlite_sequence SET seq=MAX(seq,?) WHERE name=?', args: [seq, t] });
    out.push({ sql: 'INSERT INTO sqlite_sequence(name,seq) SELECT ?,? WHERE NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name=?)', args: [t, seq, t] });
  }
  return out;
}

/** Replaces everything with the backup. Copies what is there now first; if anything is wrong, nothing changes. */
export async function restoreBackup(b: Backup): Promise<void> {
  assertComplete(b);
  await PaisheNative.restoreBackup(b.schemaVersion, restoreStatements(b));
}

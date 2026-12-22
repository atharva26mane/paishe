import { q } from './db';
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
  scanned_sms: ['sms_key', 'import_id', 'kind', 'tx_id', 'unrec_id', 'created_at'],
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
};

export type Backup = {
  app: 'paishe';
  kind: 'backup';
  schemaVersion: number;
  exportedAt: string;
  tables: Record<string, Record<string, unknown>[]>;
};

export async function buildBackup(): Promise<Backup> {
  const tables: Record<string, Record<string, unknown>[]> = {};
  for (const [t, cols] of Object.entries(BACKUP_TABLES)) {
    tables[t] = await q(`SELECT ${cols.join(',')} FROM ${t}`);
  }
  return { app: 'paishe', kind: 'backup', schemaVersion: PaisheNative.schemaVersion(), exportedAt: new Date().toISOString(), tables };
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
  if (!b || b.app !== 'paishe' || b.kind !== 'backup' || typeof b.tables !== 'object') throw new Error('This file is not a Paishe backup.');
  if (typeof b.schemaVersion !== 'number' || b.schemaVersion > currentSchema)
    throw new Error('This backup is from a newer Paishe. Update the app first.');
  const txs = Array.isArray(b.tables.transactions) ? b.tables.transactions : [];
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

/** Statements that REPLACE all current data with the backup (run in one transaction). */
export function restoreStatements(b: Backup): { sql: string; args: unknown[] }[] {
  const out: { sql: string; args: unknown[] }[] = [];
  for (const t of Object.keys(BACKUP_TABLES)) out.push({ sql: `DELETE FROM ${t}`, args: [] });
  out.push({ sql: 'DELETE FROM import_staging', args: [] });
  out.push({ sql: "DELETE FROM sqlite_sequence WHERE name IN ('categories','transactions','owed','owed_payments','unrecognized','reports','imports','statement_imports','statement_fills')", args: [] });
  for (const [t, allowed] of Object.entries(BACKUP_TABLES)) {
    const rows = Array.isArray(b.tables[t]) ? b.tables[t] : [];
    for (const row of rows) {
      const cols = allowed.filter((c) => Object.prototype.hasOwnProperty.call(row, c));
      if (!cols.length) continue;
      out.push({
        sql: `INSERT INTO ${t}(${cols.join(',')}) VALUES(${cols.map(() => '?').join(',')})`,
        args: cols.map((c) => {
          const v = row[c];
          return v === undefined ? null : (v as unknown);
        }),
      });
    }
  }
  return out;
}

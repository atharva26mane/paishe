import PaisheNative, { Row } from './native';

export type TxType = 'DEBIT' | 'CREDIT' | 'REFUND';

export type Tx = {
  id: number;
  type: TxType;
  amount_paise: number;
  merchant: string | null;
  account_last4: string | null;
  upi_ref: string | null;
  balance_after_paise: number | null;
  raw_text: string | null;
  source: string;
  sender: string | null;
  occurred_at: number;
  created_at: number;
  category_id: number | null;
  need_want: 'NEED' | 'WANT' | null;
  note: string | null;
  status: 'PENDING' | 'DONE' | 'IMPORTED';
  suggested_role: string | null;
  category_name: string | null;
  category_skip: number | null;
  merchant_raw: string | null;
  name_key: string | null;
  bank: string | null;
  import_id: number | null;
  user_edited: number;
  category_by: string | null;
  /** 'REVERSED' = failed + reversed payment: left out of totals */
  out_of_totals: string | null;
};

export type Cat = {
  id: number;
  kind: 'CATEGORY' | 'SOURCE';
  name: string;
  sort_order: number;
  skip_totals: number;
  role: string | null;
};

export type Due = { friend: string; due: number };

export type OwedRow = {
  id: number;
  direction: 'THEY_OWE' | 'I_OWE';
  friend: string;
  amount_paise: number;
  paid_paise: number;
  note: string | null;
  created_at: number;
  settled_at: number | null;
  origin_tx_id: number | null;
};

export type Unrecognized = {
  id: number;
  raw_text: string;
  sender: string | null;
  source: string;
  received_at: number;
  status: string;
  format_key: string | null;
  bank: string | null;
  import_id: number | null;
};

export async function q<T = Row>(sql: string, args: unknown[] = []): Promise<T[]> {
  return (await PaisheNative.dbQuery(sql, args)) as unknown as T[];
}

export async function q1<T = Row>(sql: string, args: unknown[] = []): Promise<T | null> {
  const r = await q<T>(sql, args);
  return r.length ? r[0] : null;
}

export function run(sql: string, args: unknown[] = []) {
  return PaisheNative.dbRun(sql, args);
}

export function batch(statements: { sql: string; args?: unknown[] }[]) {
  return PaisheNative.dbBatch(statements.map((s) => ({ sql: s.sql, args: s.args ?? [] })));
}

// ---------------- settings ----------------
export async function getSetting(key: string): Promise<string | null> {
  const r = await q1<{ value: string | null }>('SELECT value FROM settings WHERE key=?', [key]);
  return r ? r.value : null;
}

export function setSetting(key: string, value: string) {
  return run('INSERT OR REPLACE INTO settings(key,value) VALUES(?,?)', [key, value]);
}

export async function getJsonSetting<T>(key: string, fallback: T): Promise<T> {
  try {
    const v = await getSetting(key);
    return v == null ? fallback : (JSON.parse(v) as T);
  } catch {
    return fallback;
  }
}

export function setJsonSetting(key: string, value: unknown) {
  return setSetting(key, JSON.stringify(value));
}

// ---------------- transactions ----------------
export const TX_SELECT = `SELECT t.*, c.name AS category_name, c.skip_totals AS category_skip
  FROM transactions t LEFT JOIN categories c ON c.id = t.category_id`;

export type TxFilter = {
  from?: number | null;
  to?: number | null;
  type?: TxType | null;
  categoryId?: number | null;
  needWant?: 'NEED' | 'WANT' | null;
  pendingOnly?: boolean;
  limit?: number;
};

export async function listTransactions(f: TxFilter = {}): Promise<Tx[]> {
  const where: string[] = [];
  const args: unknown[] = [];
  if (f.from != null) {
    where.push('t.occurred_at >= ?');
    args.push(f.from);
  }
  if (f.to != null) {
    where.push('t.occurred_at <= ?');
    args.push(f.to);
  }
  if (f.type) {
    where.push('t.type = ?');
    args.push(f.type);
  }
  if (f.categoryId != null) {
    where.push('t.category_id = ?');
    args.push(f.categoryId);
  }
  if (f.needWant) {
    where.push('t.need_want = ?');
    args.push(f.needWant);
  }
  if (f.pendingOnly) where.push("t.status = 'PENDING'");
  const sql = `${TX_SELECT} ${where.length ? 'WHERE ' + where.join(' AND ') : ''} ORDER BY t.occurred_at DESC, t.id DESC LIMIT ${f.limit ?? 1000}`;
  return q<Tx>(sql, args);
}

export function getTx(id: number) {
  return q1<Tx>(`${TX_SELECT} WHERE t.id = ?`, [id]);
}

export function categories(kind: 'CATEGORY' | 'SOURCE') {
  return q<Cat>('SELECT * FROM categories WHERE kind=? ORDER BY sort_order, id', [kind]);
}

export async function counts() {
  const r = await q1<{ pending: number; unrecognized: number }>(
    `SELECT (SELECT COUNT(*) FROM transactions WHERE status='PENDING') AS pending,
            (SELECT COUNT(*) FROM unrecognized WHERE status='OPEN') AS unrecognized`,
  );
  return r ?? { pending: 0, unrecognized: 0 };
}

export type Totals = { spent: number; earned: number; refunds: number; kept: number; count: number };

/**
 * Kept = Earned + Refunds - Spent. Left out: "Self transfer / Card bill" (skip_totals) and failed + reversed
 * payments (out_of_totals). Same rule as Insights (src/lib/insights.ts).
 */
export async function totals(from: number, to: number): Promise<Totals> {
  const r = await q1<{ spent: number; earned: number; refunds: number; count: number }>(
    `SELECT
       COALESCE(SUM(CASE WHEN t.type='DEBIT' AND COALESCE(c.skip_totals,0)=0 AND t.out_of_totals IS NULL THEN t.amount_paise END),0) AS spent,
       COALESCE(SUM(CASE WHEN t.type='CREDIT' AND COALESCE(c.skip_totals,0)=0 AND t.out_of_totals IS NULL THEN t.amount_paise END),0) AS earned,
       COALESCE(SUM(CASE WHEN t.type='REFUND' AND COALESCE(c.skip_totals,0)=0 AND t.out_of_totals IS NULL THEN t.amount_paise END),0) AS refunds,
       COUNT(*) AS count
     FROM transactions t LEFT JOIN categories c ON c.id=t.category_id
     WHERE t.occurred_at BETWEEN ? AND ?`,
    [from, to],
  );
  const spent = r?.spent ?? 0;
  const earned = r?.earned ?? 0;
  const refunds = r?.refunds ?? 0;
  return { spent, earned, refunds, kept: earned + refunds - spent, count: r?.count ?? 0 };
}

// ---------------- money owed ----------------
export function dues(direction: 'THEY_OWE' | 'I_OWE') {
  return q<Due>(
    `SELECT friend, SUM(amount_paise - paid_paise) AS due FROM owed
     WHERE direction=? AND settled_at IS NULL GROUP BY friend COLLATE NOCASE
     HAVING SUM(amount_paise - paid_paise) > 0 ORDER BY friend COLLATE NOCASE`,
    [direction],
  );
}

export async function owedTotals() {
  const r = await q1<{ theyOwe: number; iOwe: number }>(
    `SELECT
      COALESCE((SELECT SUM(amount_paise - paid_paise) FROM owed WHERE direction='THEY_OWE' AND settled_at IS NULL),0) AS theyOwe,
      COALESCE((SELECT SUM(amount_paise - paid_paise) FROM owed WHERE direction='I_OWE' AND settled_at IS NULL),0) AS iOwe`,
  );
  return r ?? { theyOwe: 0, iOwe: 0 };
}

export function splitsFor(txId: number) {
  return q<OwedRow>("SELECT * FROM owed WHERE origin_tx_id=? AND direction='THEY_OWE' ORDER BY id", [txId]);
}

export function friendNames() {
  return q<{ friend: string }>(
    'SELECT friend FROM owed GROUP BY friend COLLATE NOCASE ORDER BY MAX(created_at) DESC LIMIT 30',
  ).then((r) => r.map((x) => x.friend));
}

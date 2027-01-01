import PaisheNative, { Row } from './native';
import { Countable, sumTotals, Totals } from './totals';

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
  /** 1 = under review (might be a repeat, or an unknown sender): shown, but not counted until he decides */
  held: number;
};

/** A payment in a list: everything but the original message. */
export type ListTx = Omit<Tx, 'raw_text'>;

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

// ---------------- payments ----------------
/**
 * Always read the "payments" view, never the transactions table: the view leaves out deleted payments and
 * ones joined into another. Only getTx and the review screen look behind it.
 */
const PAYMENTS = 'FROM payments t LEFT JOIN categories c ON c.id = t.category_id';
const CATEGORY_COLS = 'c.name AS category_name, c.skip_totals AS category_skip';
// the original message can be long, and no list shows it
const LIST_COLS = `t.id, t.type, t.amount_paise, t.merchant, t.account_last4, t.upi_ref, t.balance_after_paise, t.source, t.sender,
  t.occurred_at, t.created_at, t.category_id, t.need_want, t.note, t.status, t.suggested_role, t.merchant_raw, t.name_key, t.bank,
  t.import_id, t.user_edited, t.category_by, t.out_of_totals, t.held`;

export const TX_SELECT = `SELECT ${LIST_COLS}, ${CATEGORY_COLS} ${PAYMENTS}`;

/** Payments with these ids, any number of them (SQLite takes at most 999 values at a time). */
export async function txsByIds(ids: number[]): Promise<ListTx[]> {
  return inParts(ids, (part) => q<ListTx>(`${TX_SELECT} WHERE t.id IN (${marks(part)})`, part));
}

export const marks = (list: unknown[]) => list.map(() => '?').join(',');

export async function inParts<A, T>(list: A[], load: (part: A[]) => Promise<T[]>): Promise<T[]> {
  const out: T[] = [];
  for (let i = 0; i < list.length; i += 500) out.push(...(await load(list.slice(i, i + 500))));
  return out;
}

export type TxFilter = {
  from?: number | null;
  to?: number | null;
  type?: TxType | null;
  categoryId?: number | null;
  needWant?: 'NEED' | 'WANT' | null;
  /** Waiting for details. Ones under review are asked about in Needs review first. */
  pendingOnly?: boolean;
};

/** Every payment that matches, newest first. Never cut short: the totals above the list are made from it. */
export async function listTransactions(f: TxFilter = {}): Promise<ListTx[]> {
  const where: string[] = [];
  const args: unknown[] = [];
  const add = (sql: string, v: unknown) => {
    where.push(sql);
    args.push(v);
  };
  if (f.from != null) add('t.occurred_at >= ?', f.from);
  if (f.to != null) add('t.occurred_at <= ?', f.to);
  if (f.type) add('t.type = ?', f.type);
  if (f.categoryId != null) add('t.category_id = ?', f.categoryId);
  if (f.needWant) add('t.need_want = ?', f.needWant);
  if (f.pendingOnly) where.push("t.status = 'PENDING' AND t.held = 0");
  return q<ListTx>(`${TX_SELECT} ${where.length ? 'WHERE ' + where.join(' AND ') : ''} ORDER BY t.occurred_at DESC, t.id DESC`, args);
}

/** One payment. A payment that was joined into another opens that one; null if it was deleted. */
export async function getTx(id: number): Promise<Tx | null> {
  let at = id;
  for (let i = 0; i < 20; i++) {
    const r = await q1<{ merged_into: number | null }>('SELECT merged_into FROM transactions WHERE id=?', [at]);
    if (!r || r.merged_into == null) break;
    at = r.merged_into;
  }
  return q1<Tx>(`SELECT t.*, ${CATEGORY_COLS} ${PAYMENTS} WHERE t.id = ?`, [at]);
}

export function categories(kind: 'CATEGORY' | 'SOURCE') {
  return q<Cat>('SELECT * FROM categories WHERE kind=? ORDER BY sort_order, id', [kind]);
}

export async function pendingCount(): Promise<number> {
  const r = await q1<{ n: number }>("SELECT COUNT(*) AS n FROM payments WHERE status='PENDING' AND held=0");
  return r?.n ?? 0;
}

/** Totals for a date range, by the same rule as every other screen (src/lib/totals.ts). */
export async function totals(from: number, to: number): Promise<Totals> {
  return sumTotals(
    await q<Countable>(`SELECT t.type, t.amount_paise, t.out_of_totals, t.held, c.skip_totals AS category_skip ${PAYMENTS} WHERE t.occurred_at BETWEEN ? AND ?`, [from, to]),
  );
}

// ---------------- money owed ----------------
/** A split of a payment that is under review isn't owed yet: the same payment may be there already. */
export const OWED_COUNTS = 'settled_at IS NULL AND (origin_tx_id IS NULL OR origin_tx_id NOT IN (SELECT id FROM transactions WHERE held=1))';

export function dues(direction: 'THEY_OWE' | 'I_OWE') {
  return q<Due>(
    `SELECT friend, SUM(amount_paise - paid_paise) AS due FROM owed
     WHERE direction=? AND ${OWED_COUNTS} GROUP BY friend COLLATE NOCASE
     HAVING SUM(amount_paise - paid_paise) > 0 ORDER BY friend COLLATE NOCASE`,
    [direction],
  );
}

export async function owedTotals() {
  const r = await q1<{ theyOwe: number; iOwe: number }>(
    `SELECT
      COALESCE((SELECT SUM(amount_paise - paid_paise) FROM owed WHERE direction='THEY_OWE' AND ${OWED_COUNTS}),0) AS theyOwe,
      COALESCE((SELECT SUM(amount_paise - paid_paise) FROM owed WHERE direction='I_OWE' AND ${OWED_COUNTS}),0) AS iOwe`,
  );
  return r ?? { theyOwe: 0, iOwe: 0 };
}

export function splitsFor(txId: number) {
  return q<OwedRow>("SELECT * FROM owed WHERE origin_tx_id=? AND direction='THEY_OWE' ORDER BY id", [txId]);
}

/** The friend this payment settled money with, if any. */
export async function settledWith(txId: number): Promise<string | null> {
  const r = await q1<{ friend: string }>('SELECT o.friend FROM owed_payments p JOIN owed o ON o.id=p.owed_id WHERE p.tx_id=? ORDER BY p.id LIMIT 1', [txId]);
  return r?.friend ?? null;
}

export function friendNames() {
  return q<{ friend: string }>(
    'SELECT friend FROM owed GROUP BY friend COLLATE NOCASE ORDER BY MAX(created_at) DESC LIMIT 30',
  ).then((r) => r.map((x) => x.friend));
}

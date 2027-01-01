import { AlertRow, alertsOf } from './alerts';
import { inParts, ListTx, marks, q, q1, run, TX_SELECT, Tx } from './db';

/** A payment as the review screen shows it: with its alerts and its split. */
export type ReviewTx = Tx & { deleted_at: number | null; alerts: AlertRow[]; splits: { friend: string; amount_paise: number }[] };

/** "Same payment?": [newer] might be any one of [candidates], the closest in time first. */
export type Question = { newer: ReviewTx; candidates: ReviewTx[] };

export type FlagItem = { tx_id: number; kind: string; detail: string | null; tx: ReviewTx; other: ReviewTx | null };

export type JoinItem = {
  key: string;
  keep: ReviewTx;
  /** What was joined into it: a saved payment, or only an alert. */
  drop: ReviewTx | null;
  alert: AlertRow | null;
  /** The alert that separates the two again. */
  separateId: number | null;
  joinId: number | null;
  how: string;
  at: number;
};

const OPEN_PAIRS = `FROM pairs p JOIN transactions a ON a.id=p.tx_a JOIN transactions b ON b.id=p.tx_b
  WHERE p.status='OPEN' AND a.merged_into IS NULL AND b.merged_into IS NULL`;

const OPEN_FLAGS = "FROM flags f JOIN payments t ON t.id=f.tx_id WHERE f.status='OPEN'";

/**
 * A payment whose alert named nobody. Paishe never makes a name up; "Unknown SBI" is what an import writes.
 * "Leave it blank" is remembered as a closed NO_NAME flag. Cash entries are as he typed them. Not asked while
 * the payment itself is a question (the other alert may have the name), or when it failed and came back.
 */
const NO_NAME = `t.source<>'MANUAL' AND t.held=0 AND t.out_of_totals IS NULL AND (t.merchant IS NULL OR TRIM(t.merchant)='' OR
    ((t.merchant='Unknown' OR t.merchant LIKE 'Unknown %') AND t.user_edited=0))
  AND NOT EXISTS (SELECT 1 FROM flags n WHERE n.tx_id=t.id AND n.kind='NO_NAME')`;

export type ReviewCounts = { same: number; flags: number; unclear: number; names: number; total: number };

/** The number on Home. Each question, flag, unclear message and missing name counts as one. */
export async function reviewCounts(): Promise<ReviewCounts> {
  const r = await q1<Omit<ReviewCounts, 'total'>>(
    `SELECT (SELECT COUNT(DISTINCT p.tx_b) ${OPEN_PAIRS}) AS same,
            (SELECT COUNT(*) ${OPEN_FLAGS}) AS flags,
            (SELECT COUNT(*) FROM unrecognized WHERE status='OPEN') AS unclear,
            (SELECT COUNT(*) FROM payments t WHERE ${NO_NAME}) AS names`,
  );
  const c = r ?? { same: 0, flags: 0, unclear: 0, names: 0 };
  return { ...c, total: c.same + c.flags + c.unclear + c.names };
}

/** Payments by id, deleted and joined ones too, with their alerts and splits. */
async function loadTxs(ids: number[]): Promise<Map<number, ReviewTx>> {
  const list = [...new Set(ids)];
  const rows = await inParts(list, (part) =>
    q<Tx & { deleted_at: number | null }>(
      `SELECT t.*, c.name AS category_name, c.skip_totals AS category_skip FROM transactions t LEFT JOIN categories c ON c.id=t.category_id WHERE t.id IN (${marks(part)})`,
      part,
    ),
  );
  const alerts = await alertsOf(list);
  const splits = await inParts(list, (part) =>
    q<{ origin_tx_id: number; friend: string; amount_paise: number }>(
      `SELECT origin_tx_id, friend, amount_paise FROM owed WHERE direction='THEY_OWE' AND origin_tx_id IN (${marks(part)}) ORDER BY id`,
      part,
    ),
  );
  const out = new Map<number, ReviewTx>();
  for (const t of rows) out.set(t.id, { ...t, alerts: [], splits: [] });
  for (const a of alerts) if (a.tx_id != null) out.get(a.tx_id)?.alerts.push(a);
  for (const s of splits) out.get(s.origin_tx_id)?.splits.push(s);
  return out;
}

/** One question per newer payment, whatever number of saved payments it might be. */
export function groupPairs(pairs: { tx_a: number; tx_b: number }[], txs: Map<number, ReviewTx>): Question[] {
  const byNewer = new Map<number, ReviewTx[]>();
  for (const p of pairs) {
    const a = txs.get(p.tx_a);
    if (!a || !txs.has(p.tx_b)) continue;
    byNewer.set(p.tx_b, [...(byNewer.get(p.tx_b) ?? []), a]);
  }
  return [...byNewer.entries()]
    .map(([id, candidates]) => {
      const newer = txs.get(id)!;
      const gap = (t: ReviewTx) => Math.abs(t.occurred_at - newer.occurred_at);
      return { newer, candidates: [...candidates].sort((x, y) => gap(x) - gap(y) || x.id - y.id) };
    })
    .sort((x, y) => y.newer.occurred_at - x.newer.occurred_at || y.newer.id - x.newer.id);
}

export async function loadQuestions(): Promise<Question[]> {
  const pairs = await q<{ tx_a: number; tx_b: number }>(`SELECT p.tx_a, p.tx_b ${OPEN_PAIRS} ORDER BY p.id`);
  return groupPairs(pairs, await loadTxs(pairs.flatMap((p) => [p.tx_a, p.tx_b])));
}

/** The payment number inside a flag's own words ("Same ref number as payment #12, but…"). */
export function otherPayment(detail: string | null): number | null {
  const m = /#(\d+)/.exec(detail ?? '');
  return m ? Number(m[1]) : null;
}

export async function loadFlags(): Promise<FlagItem[]> {
  const rows = await q<{ tx_id: number; kind: string; detail: string | null }>(`SELECT f.tx_id, f.kind, f.detail ${OPEN_FLAGS} ORDER BY f.id DESC`);
  const others = rows.map((r) => otherPayment(r.detail)).filter((x): x is number => x != null);
  const txs = await loadTxs([...rows.map((r) => r.tx_id), ...others]);
  return rows.flatMap((r) => {
    const tx = txs.get(r.tx_id);
    const other = otherPayment(r.detail);
    return tx ? [{ ...r, tx, other: other != null ? (txs.get(other) ?? null) : null }] : [];
  });
}

export function loadNameless(): Promise<ListTx[]> {
  return q<ListTx>(`${TX_SELECT} WHERE ${NO_NAME} ORDER BY t.occurred_at DESC, t.id DESC`);
}

/** He doesn't know the name either: never asked about it again. */
export function leaveNameless(txId: number) {
  return run("INSERT OR IGNORE INTO flags(tx_id,kind,detail,status,created_at) VALUES(?,'NO_NAME',NULL,'DONE',?)", [txId, Date.now()]);
}

/**
 * Everything that was joined and can be taken apart: payments joined into one, and alerts joined by their
 * ref number. Newest first.
 */
export async function loadJoins(): Promise<JoinItem[]> {
  const joins = await q<{ id: number; keep_id: number; drop_id: number; how: string; created_at: number; ev: number | null }>(
    // ev: an alert this join moved (and no earlier join did), which is what "two payments" works on
    `SELECT j.id, j.keep_id, j.drop_id, j.how, j.created_at,
       (SELECT MIN(c.row_id) FROM join_changes c WHERE c.join_id=j.id AND c.tbl='evidence' AND NOT EXISTS (
          SELECT 1 FROM join_changes e JOIN joins i ON i.id=e.join_id WHERE e.tbl='evidence' AND e.row_id=c.row_id AND i.id<j.id AND i.undone_at IS NULL)) AS ev
     FROM joins j WHERE j.undone_at IS NULL AND j.drop_id IS NOT NULL ORDER BY j.id DESC`,
  );
  const proven = await q<{ id: number; tx_id: number; created_at: number }>(
    `SELECT e.id, e.tx_id, e.created_at FROM evidence e JOIN payments t ON t.id=e.tx_id WHERE e.decision='JOINED'
       AND (SELECT COUNT(*) FROM evidence o WHERE o.tx_id=e.tx_id)>1 ORDER BY e.id DESC`,
  );
  const txs = await loadTxs([...joins.flatMap((j) => [j.keep_id, j.drop_id]), ...proven.map((e) => e.tx_id)]);
  const out: JoinItem[] = [];
  for (const j of joins) {
    const keep = txs.get(j.keep_id);
    const drop = txs.get(j.drop_id);
    if (keep && drop) out.push({ key: `j${j.id}`, keep, drop, alert: null, separateId: j.ev, joinId: j.id, how: j.how, at: j.created_at });
  }
  for (const e of proven) {
    const keep = txs.get(e.tx_id);
    const alert = keep?.alerts.find((a) => a.id === e.id);
    if (keep && alert) out.push({ key: `e${e.id}`, keep, drop: null, alert, separateId: e.id, joinId: null, how: 'PROOF', at: e.created_at });
  }
  return out.sort((a, b) => b.at - a.at);
}

export function howLabel(how: string): string {
  return how === 'YOU' ? 'You said they are the same' : 'Same ref number, amount and type';
}

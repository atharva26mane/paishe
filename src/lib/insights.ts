import type { TxType } from './db';
import { addTo, emptyStats, standing, Stats } from './totals';

/** One payment as Insights needs it. */
export type InsightTx = {
  id: number;
  type: TxType;
  amount_paise: number;
  occurred_at: number;
  merchant: string | null;
  /** name key after joins (joined names share one) */
  eff_key: string | null;
  /** name chosen when names were joined */
  group_name: string | null;
  bank: string | null;
  category_name: string | null;
  category_skip: number | null;
  out_of_totals: string | null;
  /** 1 = under review, not counted until he decides */
  held?: number | null;
};

export type View = 'name' | 'month' | 'category' | 'bank';
export type Sort = 'amount' | 'count' | 'date';

export type GroupRow = Stats & { key: string; label: string };

export type Insights = { rows: GroupRow[]; total: Stats; leftOut: InsightTx[]; review: InsightTx[] };

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

export function nameOf(t: InsightTx): string {
  return t.group_name ?? t.merchant ?? 'Unknown';
}

export function monthKey(ms: number): string {
  const d = new Date(ms);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`;
}

export function monthLabel(key: string): string {
  const [y, m] = key.split('-');
  return `${MONTHS[parseInt(m, 10) - 1]} ${y}`;
}

/** The group a payment belongs to in a view. Every payment is in exactly one group per view. */
export function groupOf(t: InsightTx, view: View): { key: string; label: string } {
  switch (view) {
    case 'name': {
      const key = t.eff_key ?? `?${nameOf(t).toLowerCase()}`;
      return { key, label: nameOf(t) };
    }
    case 'month': {
      const key = monthKey(t.occurred_at);
      return { key, label: monthLabel(key) };
    }
    case 'category':
      return t.category_name ? { key: `c:${t.category_name}`, label: t.category_name } : { key: 'none', label: 'No category yet' };
    case 'bank':
      return { key: t.bank ?? 'Unknown', label: t.bank ?? 'Unknown' };
  }
}

export function matchesSearch(t: InsightTx, search: string): boolean {
  const s = search.trim().toLowerCase();
  if (!s) return true;
  return nameOf(t).toLowerCase().includes(s) || (t.merchant ?? '').toLowerCase().includes(s);
}

/**
 * Groups payments for one view. All four views use the same payments, so the grand total is the same
 * in every view (for the same dates and search).
 */
export function buildInsights(txs: InsightTx[], view: View, opts: { search?: string; sort?: Sort } = {}): Insights {
  const shown = txs.filter((t) => matchesSearch(t, opts.search ?? ''));
  const total = emptyStats();
  const leftOut: InsightTx[] = [];
  const review: InsightTx[] = [];
  const groups = new Map<string, GroupRow & { names: Map<string, number> }>();
  for (const t of shown) {
    const s = standing(t);
    if (s !== 'COUNTED') {
      (s === 'REVIEW' ? review : leftOut).push(t);
      continue;
    }
    addTo(total, t);
    const g = groupOf(t, view);
    let row = groups.get(g.key);
    if (!row) {
      row = { key: g.key, label: g.label, ...emptyStats(), names: new Map() };
      groups.set(g.key, row);
    }
    addTo(row, t);
    // a name group shows its most used spelling (or the name chosen when joining)
    if (view === 'name') row.names.set(g.label, (row.names.get(g.label) ?? 0) + 1);
  }
  const rows: GroupRow[] = [...groups.values()].map(({ names, ...r }) => {
    if (view === 'name' && names.size > 1) {
      r.label = [...names.entries()].sort((a, b) => b[1] - a[1])[0][0];
    }
    return r;
  });
  const sort: Sort = opts.sort ?? (view === 'month' ? 'date' : 'amount');
  rows.sort((a, b) => {
    if (sort === 'count') return b.count - a.count || a.label.localeCompare(b.label);
    if (sort === 'date') return b.key.localeCompare(a.key);
    return b.spent + b.earned + b.refunds - (a.spent + a.earned + a.refunds) || a.label.localeCompare(b.label);
  });
  return { rows, total, leftOut, review };
}

/** Payments of one group (for the list screen). 'left-out' and 'review' = the ones not in any total. */
export function txsOfGroup(txs: InsightTx[], view: View, key: string, search = ''): InsightTx[] {
  return txs
    .filter((t) => matchesSearch(t, search))
    .filter((t) => {
      const s = standing(t);
      if (key === 'left-out') return s === 'LEFT_OUT';
      if (key === 'review') return s === 'REVIEW';
      return s === 'COUNTED' && groupOf(t, view).key === key;
    });
}

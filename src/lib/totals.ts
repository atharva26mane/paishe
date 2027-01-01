import type { TxType } from './db';

/**
 * The one rule for what counts. Home, Transactions, Insights, the day headings and Copy for AI all use it,
 * so they can't show different totals.
 *
 * Not counted:
 *  - left out for good: "Self transfer / Card bill" (category_skip), failed + reversed (out_of_totals)
 *  - under review (held): might be a payment that is already counted, or money from an unknown sender.
 *    Shown beside the total until he decides.
 */
export type Countable = {
  type: TxType;
  amount_paise: number;
  category_skip: number | null;
  out_of_totals: string | null;
  held?: number | null;
};

export type Stats = { spent: number; earned: number; refunds: number; kept: number; count: number };
export type Totals = Stats & {
  /** "₹X under review" */
  review: number;
  reviewCount: number;
  leftOutCount: number;
};

export type Standing = 'COUNTED' | 'LEFT_OUT' | 'REVIEW';

export function standing(t: Countable): Standing {
  if (t.out_of_totals || t.category_skip) return 'LEFT_OUT';
  return t.held ? 'REVIEW' : 'COUNTED';
}

export function included(t: Countable): boolean {
  return standing(t) === 'COUNTED';
}

export function emptyStats(): Stats {
  return { spent: 0, earned: 0, refunds: 0, kept: 0, count: 0 };
}

/** Kept = Earned + Refunds - Spent. */
export function addTo(s: Stats, t: Countable) {
  if (t.type === 'DEBIT') s.spent += t.amount_paise;
  else if (t.type === 'CREDIT') s.earned += t.amount_paise;
  else s.refunds += t.amount_paise;
  s.count += 1;
  s.kept = s.earned + s.refunds - s.spent;
}

export function sumTotals(txs: Countable[]): Totals {
  const out: Totals = { ...emptyStats(), review: 0, reviewCount: 0, leftOutCount: 0 };
  for (const t of txs) {
    const s = standing(t);
    if (s === 'COUNTED') addTo(out, t);
    else if (s === 'LEFT_OUT') out.leftOutCount += 1;
    else {
      out.review += t.amount_paise;
      out.reviewCount += 1;
    }
  }
  return out;
}

import type { Tx, TxType } from './db';
import { hm, parseYmd, ymd } from './dates';
import { plainAmount } from './money';

/** What is in the boxes of the payment form, as text. */
export type Draft = {
  type: TxType;
  amount: string;
  merchant: string;
  date: string;
  time: string;
  categoryId: number | null;
  needWant: 'NEED' | 'WANT' | null;
  note: string;
};

type Source = Pick<Tx, 'type' | 'amount_paise' | 'merchant' | 'occurred_at' | 'category_id' | 'need_want' | 'note'>;

export function draftOf(tx: Source): Draft {
  const at = new Date(tx.occurred_at);
  return {
    type: tx.type,
    amount: plainAmount(tx.amount_paise),
    merchant: tx.merchant ?? '',
    date: ymd(at),
    time: hm(at),
    categoryId: tx.category_id,
    needWant: tx.need_want,
    note: tx.note ?? '',
  };
}

export function blankDraft(now = new Date()): Draft {
  return { type: 'DEBIT', amount: '', merchant: '', date: ymd(now), time: hm(now), categoryId: null, needWant: null, note: '' };
}

const KEYS: (keyof Draft)[] = ['type', 'amount', 'merchant', 'date', 'time', 'categoryId', 'needWant', 'note'];

export function sameDraft(a: Draft, b: Draft): boolean {
  return KEYS.every((k) => a[k] === b[k]);
}

/**
 * The payment changed while the form was open (another alert filled a name, he answered in the popup).
 * Boxes he left alone ([mine] still equals [base]) follow the payment; what he typed stays.
 */
export function rebase(mine: Draft, base: Draft, next: Draft): Draft {
  const out: Draft = { ...next };
  const keep = <K extends keyof Draft>(k: K) => {
    if (mine[k] !== base[k]) out[k] = mine[k];
  };
  KEYS.forEach(keep);
  return out;
}

/**
 * The payment's time. The form shows minutes only, so a payment whose date and time weren't touched keeps
 * its exact time, and one moved to another day keeps its seconds. null = not a date and time.
 */
export function whenPaid(date: string, time: string, original: number | null): number | null {
  const day = parseYmd(date);
  const m = /^(\d{1,2}):(\d{2})$/.exec(time.trim());
  if (day == null || !m) return null;
  const h = Number(m[1]);
  const min = Number(m[2]);
  if (h > 23 || min > 59) return null;
  const was = original != null ? new Date(original) : null;
  const sameMinute = was != null && was.getHours() === h && was.getMinutes() === min;
  const d = new Date(day);
  d.setHours(h, min, sameMinute ? was.getSeconds() : 0, sameMinute ? was.getMilliseconds() : 0);
  return d.getTime();
}

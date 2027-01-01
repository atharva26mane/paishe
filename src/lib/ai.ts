import type { TxType } from './db';
import { plainAmount } from './money';
import { standing, sumTotals } from './totals';

// ---------------- Copy ----------------

export type CopyTx = {
  id: number;
  occurred_at: number;
  type: TxType;
  amount_paise: number;
  merchant: string | null;
  category_name: string | null;
  need_want: string | null;
  note: string | null;
  /** Why Paishe leaves it out of totals, if it does (see totals.ts). */
  category_skip?: number | null;
  out_of_totals?: string | null;
  held?: number | null;
  splits: { friend: string; amount_paise: number }[];
};

export type CopyInput = {
  fromYmd: string;
  toYmd: string;
  categories: string[];
  sources: string[];
  txs: CopyTx[];
  theyOwe: { friend: string; due: number }[];
  iOwe: { friend: string; due: number }[];
};

/** Keeps one item per line and the | separator safe. */
function cell(s: string | null | undefined): string {
  if (s == null) return '-';
  const t = s.replace(/[|\r\n]+/g, ' ').replace(/\s+/g, ' ').trim();
  return t || '-';
}

/** Category names as they look in the copy: "Food | Office" can't have its | there. Compare names with this. */
export function sameName(a: string, b: string): boolean {
  return cell(a).toLowerCase() === cell(b).toLowerCase();
}

/** Marks a payment that is in no total, so the AI doesn't add it up. */
function mark(t: CopyTx): string | null {
  const s = standing(full(t));
  if (s === 'REVIEW') return 'NOT COUNTED: under review, may not be a payment of its own';
  if (s === 'LEFT_OUT') return t.out_of_totals ? 'NOT COUNTED: failed, money came back' : 'NOT COUNTED: own transfer / card bill';
  return null;
}

function full(t: CopyTx) {
  return { ...t, category_skip: t.category_skip ?? null, out_of_totals: t.out_of_totals ?? null };
}

function stamp(ms: number): string {
  const d = new Date(ms);
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
}

export function txCode(id: number) {
  return `T${id}`;
}

export function buildCopyText(i: CopyInput): string {
  const lines: string[] = [];
  lines.push('You are my personal finance helper. Below are my transactions from Paishe (my tracker app).');
  lines.push('Analyse them and reply ONLY in the exact format described at the end. No extra text, no markdown, no tables.');
  lines.push('');
  lines.push(`PERIOD: ${i.fromYmd} to ${i.toYmd}`);
  lines.push('CURRENCY: INR');
  lines.push(`MY DEBIT CATEGORIES: ${i.categories.map(cell).join(', ')}`);
  lines.push(`MY CREDIT SOURCES: ${i.sources.map(cell).join(', ')}`);
  lines.push('');
  lines.push('TRANSACTIONS (id | date time | type | amount | merchant/person | category | need/want | split | note):');
  for (const t of i.txs) {
    const split = t.splits.length ? t.splits.map((s) => `${cell(s.friend)} owes ${plainAmount(s.amount_paise)}`).join(', ') : '-';
    const nw = t.type === 'DEBIT' ? (t.need_want === 'NEED' ? 'Need' : t.need_want === 'WANT' ? 'Want' : '-') : '-';
    const cells = [txCode(t.id), stamp(t.occurred_at), t.type, plainAmount(t.amount_paise), cell(t.merchant), t.category_name ? cell(t.category_name) : '(none)', nw, split, cell(t.note)];
    const why = mark(t);
    lines.push((why ? [...cells, why] : cells).join(' | '));
  }
  if (!i.txs.length) lines.push('(no transactions)');
  lines.push('');
  const sum = sumTotals(i.txs.map(full));
  lines.push('PAISHE TOTALS (already correct):');
  lines.push(`Spent ${plainAmount(sum.spent)} | Earned ${plainAmount(sum.earned)} | Refunds ${plainAmount(sum.refunds)} | Kept ${plainAmount(sum.kept)}`);
  lines.push('');
  lines.push('OPEN MONEY OWED TO ME:');
  if (i.theyOwe.length) i.theyOwe.forEach((o) => lines.push(`${cell(o.friend)} | ${plainAmount(o.due)}`));
  else lines.push('(none)');
  lines.push('');
  lines.push('OPEN MONEY I OWE:');
  if (i.iOwe.length) i.iOwe.forEach((o) => lines.push(`${cell(o.friend)} | ${plainAmount(o.due)}`));
  else lines.push('(none)');
  lines.push('');
  lines.push('RULES:');
  lines.push('- Give a category to every transaction that has "(none)", and correct obviously wrong ones. Use ONLY my category/source names above.');
  lines.push('- Spent = sum of DEBIT. Earned = sum of CREDIT. Refunds = sum of REFUND. Kept = Earned + Refunds - Spent.');
  lines.push('- Lines that end with "NOT COUNTED" are in no total: leave them out of every sum and every CAT line.');
  lines.push('- Use the PAISHE TOTALS above for the TOTAL lines.');
  lines.push('- Give 3 to 6 short tips or warnings in simple language.');
  lines.push('');
  lines.push('REPLY FORMAT (copy exactly, one item per line, use | as separator, numbers without commas or ₹):');
  lines.push('PAISHE-REPORT v1');
  lines.push(`PERIOD|${i.fromYmd}|${i.toYmd}`);
  lines.push('TOTAL|SPENT|<number>');
  lines.push('TOTAL|EARNED|<number>');
  lines.push('TOTAL|REFUNDS|<number>');
  lines.push('TOTAL|KEPT|<number>');
  lines.push('CAT|<category name>|<number>');
  lines.push('TX|<transaction id>|<category or source name>');
  lines.push('TIP|<one short tip>');
  lines.push('OWED|<friend name>|<number>');
  lines.push('IOWE|<friend name>|<number>');
  lines.push('END');
  lines.push('');
  lines.push('(Repeat CAT / TX / TIP / OWED / IOWE lines as many times as needed. TX lines are only needed for transactions whose category should be set or changed.)');
  return lines.join('\n');
}

// ---------------- Paste ----------------

export type ParsedReport = {
  found: boolean;
  period: { from: string; to: string } | null;
  totals: { spent: number | null; earned: number | null; refunds: number | null; kept: number | null };
  cats: { name: string; amount: number }[];
  tx: { id: number; label: string; line: string }[];
  tips: string[];
  owed: { friend: string; amount: number }[];
  iowe: { friend: string; amount: number }[];
  unreadable: string[];
};

/** "₹1,250.50" / "Rs 500" / "INR 1,00,000" / "450" -> paise. null if not a number. */
export function parseNumber(s: string): number | null {
  const t = s.replace(/₹|rs\.?|inr/gi, '').replace(/[,\s]/g, '').trim();
  if (!/^-?\d+(\.\d+)?$/.test(t)) return null;
  return Math.round(parseFloat(t) * 100);
}

/** "CAT|Food | Office|450": the number is the last part that is one, the name is everything before it. */
function nameAndNumber(parts: string[]): { name: string; amount: number } | null {
  for (let i = parts.length - 1; i >= 2; i--) {
    const amount = parseNumber(parts[i]);
    const name = parts.slice(1, i).join(' | ');
    if (amount != null) return name ? { name, amount } : null;
  }
  return null;
}

const HEADER = /PAISHE-REPORT\s*v1/i;

export function parseReply(text: string): ParsedReport {
  const r: ParsedReport = {
    found: false,
    period: null,
    totals: { spent: null, earned: null, refunds: null, kept: null },
    cats: [],
    tx: [],
    tips: [],
    owed: [],
    iowe: [],
    unreadable: [],
  };
  const all = text.replace(/\r\n?/g, '\n').split('\n');
  const start = all.findIndex((l) => HEADER.test(l));
  if (start < 0) return r;
  r.found = true;

  for (let i = start + 1; i < all.length; i++) {
    let line = all[i].trim();
    if (!line) continue;
    if (/^`{3,}/.test(line)) continue; // code fences
    line = line.replace(/^[-*•]\s+/, '').replace(/^\*\*(.*)\*\*$/, '$1').trim();
    if (/^END\b/i.test(line) && !line.includes('|')) break;
    const parts = line.split('|').map((p) => p.trim());
    const key = parts[0].toUpperCase();
    const bad = () => r.unreadable.push(all[i].trim());

    if (key === 'PERIOD') {
      if (parts.length >= 3 && parts[1] && parts[2]) r.period = { from: parts[1], to: parts[2] };
      else bad();
    } else if (key === 'TOTAL') {
      const which = (parts[1] ?? '').toUpperCase();
      const n = parts[2] != null ? parseNumber(parts[2]) : null;
      if (n == null || !['SPENT', 'EARNED', 'REFUNDS', 'KEPT'].includes(which)) bad();
      else r.totals[which.toLowerCase() as 'spent' | 'earned' | 'refunds' | 'kept'] = n;
    } else if (key === 'CAT') {
      const l = nameAndNumber(parts);
      if (!l) bad();
      else r.cats.push({ name: l.name, amount: l.amount });
    } else if (key === 'TX') {
      const m = /^T?(\d+)$/i.exec(parts[1] ?? '');
      // a category name may have | in it
      const label = parts.slice(2).join(' | ').replace(/(\s*\|\s*)+$/, '');
      if (!m || !label) bad();
      else r.tx.push({ id: Number(m[1]), label, line: all[i].trim() });
    } else if (key === 'TIP') {
      const t = parts.slice(1).join('|').trim();
      if (!t) bad();
      else r.tips.push(t);
    } else if (key === 'OWED' || key === 'IOWE') {
      const l = nameAndNumber(parts);
      if (!l) bad();
      else (key === 'OWED' ? r.owed : r.iowe).push({ friend: l.name, amount: l.amount });
    } else {
      bad();
    }
  }
  return r;
}

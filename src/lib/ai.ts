import { plainAmount } from './money';

// ---------------- Copy ----------------

export type CopyTx = {
  id: number;
  occurred_at: number;
  type: string;
  amount_paise: number;
  merchant: string | null;
  category_name: string | null;
  need_want: string | null;
  note: string | null;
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
  lines.push(`MY DEBIT CATEGORIES: ${i.categories.join(', ')}`);
  lines.push(`MY CREDIT SOURCES: ${i.sources.join(', ')}`);
  lines.push('');
  lines.push('TRANSACTIONS (id | date time | type | amount | merchant/person | category | need/want | split | note):');
  for (const t of i.txs) {
    const split = t.splits.length ? t.splits.map((s) => `${cell(s.friend)} owes ${plainAmount(s.amount_paise)}`).join(', ') : '-';
    const nw = t.type === 'DEBIT' ? (t.need_want === 'NEED' ? 'Need' : t.need_want === 'WANT' ? 'Want' : '-') : '-';
    lines.push(
      [txCode(t.id), stamp(t.occurred_at), t.type, plainAmount(t.amount_paise), cell(t.merchant), t.category_name ? cell(t.category_name) : '(none)', nw, split, cell(t.note)].join(' | '),
    );
  }
  if (!i.txs.length) lines.push('(no transactions)');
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
  lines.push('- Leave transactions in "Self transfer / Card bill" out of Spent and Earned.');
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
      const n = parts[2] != null ? parseNumber(parts[2]) : null;
      if (!parts[1] || n == null) bad();
      else r.cats.push({ name: parts[1], amount: n });
    } else if (key === 'TX') {
      const m = /^T?(\d+)$/i.exec(parts[1] ?? '');
      if (!m || !parts[2]) bad();
      else r.tx.push({ id: Number(m[1]), label: parts[2], line: all[i].trim() });
    } else if (key === 'TIP') {
      const t = parts.slice(1).join('|').trim();
      if (!t) bad();
      else r.tips.push(t);
    } else if (key === 'OWED' || key === 'IOWE') {
      const n = parts[2] != null ? parseNumber(parts[2]) : null;
      if (!parts[1] || n == null) bad();
      else (key === 'OWED' ? r.owed : r.iowe).push({ friend: parts[1], amount: n });
    } else {
      bad();
    }
  }
  return r;
}

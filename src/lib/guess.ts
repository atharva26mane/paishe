import { parseAmountInput, plainAmount } from './money';

/** Best guess of the amount in an unclear message (user can fix it). */
export function guessAmount(text: string): string {
  const m =
    /(?:rs\.?|inr|₹)\s*[:.]?\s*(\d{1,3}(?:,\d{2,3})+(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?)/i.exec(text) ??
    /\b(?:by|for|of|with)\s+(\d[\d,]*\.\d{2})\b/i.exec(text);
  if (!m) return '';
  const p = parseAmountInput(m[1]);
  return p ? plainAmount(p) : '';
}

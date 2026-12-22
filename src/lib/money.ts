/** ₹ with Indian grouping. Drops ".00". 4500 -> "₹45", 125050 -> "₹1,250.50", 10000000 -> "₹1,00,000" */
export function formatMoney(paise: number, symbol = true): string {
  const neg = paise < 0;
  const abs = Math.round(Math.abs(paise));
  const rupees = Math.floor(abs / 100);
  const p = abs % 100;
  const s = String(rupees);
  let grouped = s;
  if (s.length > 3) {
    const last3 = s.slice(-3);
    let rest = s.slice(0, -3);
    const parts: string[] = [];
    while (rest.length > 2) {
      parts.unshift(rest.slice(-2));
      rest = rest.slice(0, -2);
    }
    if (rest.length) parts.unshift(rest);
    grouped = `${parts.join(',')},${last3}`;
  }
  const dec = p === 0 ? '' : `.${String(p).padStart(2, '0')}`;
  return `${neg ? '-' : ''}${symbol ? '₹' : ''}${grouped}${dec}`;
}

/** Plain number for inputs and the AI copy: 125050 -> "1250.5", 4500 -> "45" */
export function plainAmount(paise: number): string {
  const r = Math.round(paise) / 100;
  return Number.isInteger(r) ? String(r) : r.toFixed(2).replace(/0$/, '');
}

/** "1,250.5" / "₹ 1,250" / "Rs 45" -> paise. null if invalid or <= 0. */
export function parseAmountInput(text: string): number | null {
  const t = text.replace(/₹|rs\.?|inr/gi, '').replace(/,/g, '').trim();
  if (!/^\d{1,9}(\.\d{0,2})?$/.test(t)) return null;
  const [r, d = ''] = t.split('.');
  const v = parseInt(r, 10) * 100 + parseInt((d + '00').slice(0, 2), 10);
  return v > 0 ? v : null;
}

export function headline(type: string, paise: number, who: string | null | undefined): string {
  const a = formatMoney(paise);
  const w = who && who.trim() ? who.trim() : null;
  if (type === 'DEBIT') return w ? `${a} paid to ${w}` : `${a} paid`;
  if (type === 'CREDIT') return w ? `${a} received from ${w}` : `${a} received`;
  return w ? `${a} refund from ${w}` : `${a} refund`;
}

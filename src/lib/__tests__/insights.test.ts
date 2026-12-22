import { guessAmountIndex, numbersIn } from '../formats';
import { buildInsights, InsightTx, txsOfGroup, View } from '../insights';

/** Fake payments only (no real SMS). Deterministic random so failures repeat. */
function fakeTxs(n: number): InsightTx[] {
  let seed = 7;
  const rnd = () => {
    seed = (seed * 1103515245 + 12345) % 2147483648;
    return seed / 2147483648;
  };
  const names = ['SWIGGY', 'Swiggy Ltd', 'ZOMATO', 'RAHUL SHARMA', 'Unknown SBI', 'ACME CORP'];
  const banks = ['SBI', 'ICICI', 'Axis', null];
  const cats: [string | null, number][] = [['Food', 0], ['Travel', 0], [null, 0], ['Self transfer / Card bill', 1], ['Salary', 0]];
  const types = ['DEBIT', 'DEBIT', 'DEBIT', 'CREDIT', 'REFUND'] as const;
  const out: InsightTx[] = [];
  for (let i = 0; i < n; i++) {
    const name = names[Math.floor(rnd() * names.length)];
    const joined = name.toLowerCase().startsWith('swiggy');
    const [cat, skip] = cats[Math.floor(rnd() * cats.length)];
    out.push({
      id: i + 1,
      type: types[Math.floor(rnd() * types.length)],
      amount_paise: Math.floor(rnd() * 500000) + 100,
      occurred_at: Date.UTC(2025, 0, 1) + Math.floor(rnd() * 700) * 86400000,
      merchant: name,
      eff_key: joined ? 'swiggy' : name.toLowerCase(),
      group_name: joined ? 'Swiggy' : null,
      bank: banks[Math.floor(rnd() * banks.length)],
      category_name: cat,
      category_skip: skip,
      out_of_totals: rnd() < 0.03 ? 'REVERSED' : null,
    });
  }
  return out;
}

const VIEWS: View[] = ['name', 'month', 'category', 'bank'];

describe('Insights', () => {
  const txs = fakeTxs(5000);

  it('all four views give the same grand totals', () => {
    const totals = VIEWS.map((v) => buildInsights(txs, v).total);
    for (const t of totals) expect(t).toEqual(totals[0]);
  });

  it('rows add up to the grand total in every view', () => {
    for (const v of VIEWS) {
      const r = buildInsights(txs, v);
      const sum = r.rows.reduce(
        (a, x) => ({ spent: a.spent + x.spent, earned: a.earned + x.earned, refunds: a.refunds + x.refunds, count: a.count + x.count }),
        { spent: 0, earned: 0, refunds: 0, count: 0 },
      );
      expect(sum.spent).toBe(r.total.spent);
      expect(sum.earned).toBe(r.total.earned);
      expect(sum.refunds).toBe(r.total.refunds);
      expect(sum.count).toBe(r.total.count);
    }
  });

  it('kept = earned + refunds - spent, and left-out payments are not counted', () => {
    const r = buildInsights(txs, 'bank');
    expect(r.total.kept).toBe(r.total.earned + r.total.refunds - r.total.spent);
    for (const row of r.rows) expect(row.kept).toBe(row.earned + row.refunds - row.spent);
    const left = txs.filter((t) => t.out_of_totals || t.category_skip);
    expect(r.leftOut.length).toBe(left.length);
    expect(r.total.count + r.leftOut.length).toBe(txs.length);
  });

  it('same totals with a search, in all views', () => {
    const totals = VIEWS.map((v) => buildInsights(txs, v, { search: 'swig' }).total);
    for (const t of totals) expect(t).toEqual(totals[0]);
    expect(totals[0].count).toBeGreaterThan(0);
  });

  it('joined names are one row, shown by the chosen name', () => {
    const r = buildInsights(txs, 'name');
    const sw = r.rows.filter((x) => x.label.toLowerCase().startsWith('swiggy'));
    expect(sw.length).toBe(1);
    expect(sw[0].label).toBe('Swiggy');
  });

  it('a row lists exactly its own payments', () => {
    for (const v of VIEWS) {
      const r = buildInsights(txs, v);
      for (const row of r.rows.slice(0, 5)) {
        const list = txsOfGroup(txs, v, row.key);
        expect(list.length).toBe(row.count);
      }
    }
  });

  it('sorts by amount or count', () => {
    const byCount = buildInsights(txs, 'name', { sort: 'count' }).rows;
    for (let i = 1; i < byCount.length; i++) expect(byCount[i - 1].count).toBeGreaterThanOrEqual(byCount[i].count);
    const months = buildInsights(txs, 'month').rows;
    expect(months[0].key > months[months.length - 1].key).toBe(true);
  });
});

describe('Unrecognized formats (same numbers as the native side)', () => {
  it('reads numbers in order, skipping digits inside UPI IDs', () => {
    expect(numbersIn('XYZ Wallet XX88: INR 123.50 at swiggy99@ybl on 21Dec. Bal INR 1,000.00')).toEqual(['88', '123.50', '21', '1,000.00']);
  });

  it('guesses the amount after INR / Rs', () => {
    expect(guessAmountIndex('XYZ Wallet XX88: INR 123.50 at SHOP on 21Dec. Bal INR 1,000.00')).toBe(1);
    expect(guessAmountIndex('Card 4321 used for 250.00 on 21-12')).toBe(1);
  });
});

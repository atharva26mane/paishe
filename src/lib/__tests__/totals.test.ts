import { buildInsights, InsightTx, txsOfGroup, View } from '../insights';
import { Countable, standing, sumTotals } from '../totals';

const t = (type: Countable['type'], rupees: number, extra: Partial<Countable> = {}): Countable => ({
  type,
  amount_paise: rupees * 100,
  category_skip: 0,
  out_of_totals: null,
  held: 0,
  ...extra,
});

describe('what counts', () => {
  it('counts a possible repeat once and shows the rest as under review', () => {
    const s = sumTotals([t('DEBIT', 45), t('DEBIT', 45, { held: 1 })]);
    expect(s.spent).toBe(4500);
    expect(s.count).toBe(1);
    expect(s.review).toBe(4500);
    expect(s.reviewCount).toBe(1);
    expect(s.leftOutCount).toBe(0);
  });

  it('kept = earned + refunds - spent, without self transfers and failed payments', () => {
    const s = sumTotals([
      t('CREDIT', 1000),
      t('REFUND', 50),
      t('DEBIT', 300),
      t('DEBIT', 9999, { category_skip: 1 }),
      t('DEBIT', 70, { out_of_totals: 'REVERSED' }),
      t('REFUND', 70, { out_of_totals: 'REVERSED' }),
    ]);
    expect(s.kept).toBe(75000);
    expect(s.count).toBe(3);
    expect(s.leftOutCount).toBe(3);
    expect(s.review).toBe(0);
  });

  it('a payment that is in no total anyway is not "under review"', () => {
    expect(standing(t('DEBIT', 1, { held: 1, category_skip: 1 }))).toBe('LEFT_OUT');
    expect(standing(t('DEBIT', 1, { held: 1, out_of_totals: 'REVERSED' }))).toBe('LEFT_OUT');
  });

  it('Insights gives the same totals in every view, and lists what it leaves out', () => {
    let seed = 3;
    const rnd = (n: number) => (seed = (seed * 1103515245 + 12345) % 2147483648) % n;
    const txs: InsightTx[] = Array.from({ length: 2000 }, (_, i) => ({
      id: i,
      ...t((['DEBIT', 'CREDIT', 'REFUND'] as const)[rnd(3)], 1 + rnd(900), {
        category_skip: rnd(9) === 0 ? 1 : 0,
        out_of_totals: rnd(11) === 0 ? 'REVERSED' : null,
        held: rnd(7) === 0 ? 1 : 0,
      }),
      occurred_at: Date.UTC(2026, rnd(12), 5),
      merchant: `FAKE ${rnd(5)}`,
      eff_key: `fake ${rnd(5)}`,
      group_name: null,
      bank: ['SBI', 'ICICI', null][rnd(3)],
      category_name: ['Food', 'Travel', null][rnd(3)],
    }));
    const want = sumTotals(txs);
    for (const v of ['name', 'month', 'category', 'bank'] as View[]) {
      const r = buildInsights(txs, v);
      const { spent, earned, refunds, kept, count } = want;
      expect(r.total).toEqual({ spent, earned, refunds, kept, count });
      expect(sumTotals(r.review).review).toBe(want.review);
      expect(r.leftOut.length).toBe(want.leftOutCount);
      expect(txsOfGroup(txs, v, 'review').length).toBe(want.reviewCount);
      expect(txsOfGroup(txs, v, 'left-out').length).toBe(want.leftOutCount);
    }
  });
});

import { draftOf, rebase, whenPaid } from '../form';

const tx = {
  type: 'DEBIT' as const,
  amount_paise: 4500,
  merchant: null,
  occurred_at: new Date(2026, 11, 20, 14, 5, 42, 123).getTime(),
  category_id: null,
  need_want: null,
  note: null,
};

describe('editing a payment', () => {
  it('keeps the exact time when date and time are not touched', () => {
    const d = draftOf(tx);
    expect(whenPaid(d.date, d.time, tx.occurred_at)).toBe(tx.occurred_at);
  });

  it('keeps the seconds when only the day changes, and uses a typed time as it is', () => {
    expect(whenPaid('2026-12-19', '14:05', tx.occurred_at)).toBe(new Date(2026, 11, 19, 14, 5, 42, 123).getTime());
    expect(whenPaid('2026-12-20', '9:30', tx.occurred_at)).toBe(new Date(2026, 11, 20, 9, 30).getTime());
    expect(whenPaid('2026-12-20', '09:30', null)).toBe(new Date(2026, 11, 20, 9, 30).getTime());
  });

  it('refuses what is not a date or time', () => {
    for (const [d, t] of [['2026-02-30', '10:00'], ['20-12-2026', '10:00'], ['2026-12-20', '24:00'], ['2026-12-20', '10:60'], ['2026-12-20', '']]) {
      expect(whenPaid(d, t, null)).toBeNull();
    }
  });

  it('a name another alert filled in stays, and so does what he typed', () => {
    const base = draftOf(tx);
    const mine = { ...base, note: 'chai', categoryId: 3 };
    const now = draftOf({ ...tx, merchant: 'FAKE TEA', note: null, category_id: 5, need_want: 'WANT' });
    expect(rebase(mine, base, now)).toEqual({ ...now, note: 'chai', categoryId: 3 });
  });

  it('a box he emptied stays empty', () => {
    const base = draftOf({ ...tx, merchant: 'FAKE TEA' });
    expect(rebase({ ...base, merchant: '' }, base, { ...base, note: 'x' })).toEqual({ ...base, merchant: '', note: 'x' });
  });
});

import { buildCopyText, parseNumber, parseReply } from '../ai';

const CLEAN = `PAISHE-REPORT v1
PERIOD|2026-12-01|2026-12-21
TOTAL|SPENT|1050
TOTAL|EARNED|30000
TOTAL|REFUNDS|0
TOTAL|KEPT|28950
CAT|Food|450
CAT|Travel|600
TX|T105|Travel
TIP|Food delivery is 43% of your spending.
OWED|Vedant|300
END`;

describe('parseReply', () => {
  it('reads a clean reply', () => {
    const r = parseReply(CLEAN);
    expect(r.found).toBe(true);
    expect(r.period).toEqual({ from: '2026-12-01', to: '2026-12-21' });
    expect(r.totals).toEqual({ spent: 105000, earned: 3000000, refunds: 0, kept: 2895000 });
    expect(r.cats).toEqual([
      { name: 'Food', amount: 45000 },
      { name: 'Travel', amount: 60000 },
    ]);
    expect(r.tx).toEqual([{ id: 105, label: 'Travel', line: 'TX|T105|Travel' }]);
    expect(r.tips).toEqual(['Food delivery is 43% of your spending.']);
    expect(r.owed).toEqual([{ friend: 'Vedant', amount: 30000 }]);
    expect(r.unreadable).toEqual([]);
  });

  it('ignores code fences around the reply', () => {
    const r = parseReply('```\n' + CLEAN + '\n```');
    expect(r.found).toBe(true);
    expect(r.cats.length).toBe(2);
    expect(r.unreadable).toEqual([]);
  });

  it('ignores chatter before and after', () => {
    const r = parseReply('Sure! Here is your report:\n\n' + CLEAN + '\n\nLet me know if you need anything else.');
    expect(r.found).toBe(true);
    expect(r.tips.length).toBe(1);
    expect(r.unreadable).toEqual([]);
  });

  it('accepts commas, ₹, Rs and spaces in numbers', () => {
    const r = parseReply('PAISHE-REPORT v1\nTOTAL|SPENT|₹1,050.50\nTOTAL|EARNED| Rs 30,000 \nCAT|Food|INR 1,00,000\nEND');
    expect(r.totals.spent).toBe(105050);
    expect(r.totals.earned).toBe(3000000);
    expect(r.cats[0].amount).toBe(10000000);
  });

  it('accepts any letter case and extra spaces', () => {
    const r = parseReply('paishe-report V1\n  total | spent | 100 \ncat|Food|50\ntip| Spend less \ntx|t12|Food\nend');
    expect(r.found).toBe(true);
    expect(r.totals.spent).toBe(10000);
    expect(r.cats).toEqual([{ name: 'Food', amount: 5000 }]);
    expect(r.tips).toEqual(['Spend less']);
    expect(r.tx[0].id).toBe(12);
  });

  it('collects broken lines without failing', () => {
    const r = parseReply('PAISHE-REPORT v1\nTOTAL|SPENT|abc\nCAT|Food\nHELLO|world\nTX|X9|Food\nTIP|ok tip\nEND');
    expect(r.tips).toEqual(['ok tip']);
    expect(r.unreadable).toEqual(['TOTAL|SPENT|abc', 'CAT|Food', 'HELLO|world', 'TX|X9|Food']);
  });

  it('keeps unknown transaction ids for the preview to warn about', () => {
    const r = parseReply('PAISHE-REPORT v1\nTX|T99999|Food\nEND');
    expect(r.tx).toEqual([{ id: 99999, label: 'Food', line: 'TX|T99999|Food' }]);
  });

  it('says not found when the header is missing', () => {
    expect(parseReply('random text').found).toBe(false);
  });

  it('reads bullets the AI sometimes adds', () => {
    const r = parseReply('PAISHE-REPORT v1\n- TIP|Cook at home twice a week\n* CAT|Food|10\nEND');
    expect(r.tips).toEqual(['Cook at home twice a week']);
    expect(r.cats.length).toBe(1);
  });

  it('reads IOWE lines', () => {
    expect(parseReply('PAISHE-REPORT v1\nIOWE|DJ|150\nEND').iowe).toEqual([{ friend: 'DJ', amount: 15000 }]);
  });

  it('stops at END', () => {
    const r = parseReply('PAISHE-REPORT v1\nTIP|a\nEND\nTIP|b');
    expect(r.tips).toEqual(['a']);
  });
});

describe('parseNumber', () => {
  it('handles formats', () => {
    expect(parseNumber('450')).toBe(45000);
    expect(parseNumber('₹1,250.5')).toBe(125050);
    expect(parseNumber('abc')).toBeNull();
  });
});

describe('buildCopyText', () => {
  it('builds the template with stable ids and safe cells', () => {
    const t = buildCopyText({
      fromYmd: '2026-12-01',
      toYmd: '2026-12-21',
      categories: ['Food', 'Travel'],
      sources: ['Salary'],
      txs: [
        {
          id: 104,
          occurred_at: new Date(2026, 11, 20, 13, 12).getTime(),
          type: 'DEBIT',
          amount_paise: 45000,
          merchant: 'Swiggy',
          category_name: 'Food',
          need_want: 'WANT',
          note: 'lunch | with team',
          splits: [],
        },
        {
          id: 105,
          occurred_at: new Date(2026, 11, 20, 18, 40).getTime(),
          type: 'DEBIT',
          amount_paise: 60000,
          merchant: 'Uber',
          category_name: null,
          need_want: null,
          note: null,
          splits: [{ friend: 'Vedant', amount_paise: 30000 }],
        },
      ],
      theyOwe: [{ friend: 'Vedant', due: 30000 }],
      iOwe: [],
    });
    expect(t).toContain('T104 | 2026-12-20 13:12 | DEBIT | 450 | Swiggy | Food | Want | - | lunch with team');
    expect(t).toContain('T105 | 2026-12-20 18:40 | DEBIT | 600 | Uber | (none) | - | Vedant owes 300 | -');
    expect(t).toContain('Vedant | 300');
    expect(t).toContain('PAISHE-REPORT v1');
    expect(t.trim().split('\n').some((l) => l === 'END')).toBe(true);
  });

  it('copy output parses back as a template (round trip of the format lines)', () => {
    const t = buildCopyText({ fromYmd: '2026-12-01', toYmd: '2026-12-01', categories: [], sources: [], txs: [], theyOwe: [], iOwe: [] });
    const r = parseReply(t);
    expect(r.found).toBe(true);
    expect(r.period).toEqual({ from: '2026-12-01', to: '2026-12-01' });
  });
});

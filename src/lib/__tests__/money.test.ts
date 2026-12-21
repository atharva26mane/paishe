import { monthRange, parseYmd, weekRange } from '../dates';
import { formatMoney, headline, parseAmountInput, plainAmount } from '../money';

describe('formatMoney', () => {
  it('uses Indian grouping and drops .00', () => {
    expect(formatMoney(4500)).toBe('₹45');
    expect(formatMoney(125050)).toBe('₹1,250.50');
    expect(formatMoney(10000000)).toBe('₹1,00,000');
    expect(formatMoney(123456705)).toBe('₹12,34,567.05');
    expect(formatMoney(-4500)).toBe('-₹45');
  });
  it('plain amounts for inputs', () => {
    expect(plainAmount(4500)).toBe('45');
    expect(plainAmount(125050)).toBe('1250.5');
  });
});

describe('parseAmountInput', () => {
  it('reads what people type', () => {
    expect(parseAmountInput('1,250.5')).toBe(125050);
    expect(parseAmountInput('₹ 45')).toBe(4500);
    expect(parseAmountInput('Rs 1,00,000')).toBe(10000000);
    expect(parseAmountInput('abc')).toBeNull();
    expect(parseAmountInput('0')).toBeNull();
  });
});

describe('headline', () => {
  it('matches the popup wording', () => {
    expect(headline('DEBIT', 45000, 'Swiggy')).toBe('₹450 paid to Swiggy');
    expect(headline('CREDIT', 3000000, 'ACME')).toBe('₹30,000 received from ACME');
    expect(headline('REFUND', 20000, 'Amazon')).toBe('₹200 refund from Amazon');
  });
});

describe('dates', () => {
  it('month runs from the 1st', () => {
    const r = monthRange(new Date(2026, 11, 21));
    expect(new Date(r.from).getDate()).toBe(1);
    expect(new Date(r.to).getDate()).toBe(31);
  });
  it('week starts Monday', () => {
    const r = weekRange(new Date(2026, 11, 21)); // Monday
    expect(new Date(r.from).getDay()).toBe(1);
  });
  it('parses yyyy-mm-dd', () => {
    expect(parseYmd('2026-12-01')).toBe(new Date(2026, 11, 1).getTime());
    expect(parseYmd('2026-13-01')).toBeNull();
  });
});

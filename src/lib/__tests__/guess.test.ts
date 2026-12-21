import { guessAmount } from '../guess';

describe('guessAmount', () => {
  it('finds Rs / INR / ₹ amounts', () => {
    expect(guessAmount('Rs 500 processed for XXXX via your account')).toBe('500');
    expect(guessAmount('INR 1,250.50 adjusted')).toBe('1250.5');
  });
  it('finds SBI style amounts without currency', () => {
    expect(guessAmount('A/C X6337 adjusted by 45.00 on date 21Dec26')).toBe('45');
  });
  it('gives empty when unsure', () => {
    expect(guessAmount('hello')).toBe('');
  });
});

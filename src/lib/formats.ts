/**
 * Same rules as the native Formats.numbers() (logic/Formats.kt): UPI IDs are blanked first, then numbers are
 * read in order. The Unrecognized screen shows these as choices; the native side uses the chosen index
 * for every message of the same format.
 */
const NUMBER = /\d+(?:,\d+)*(?:\.\d+)?/g;
const VPA = /\S+@\S+/g;

export function normalize(text: string): string {
  return text
    .replace(/\u00A0/g, ' ')
    .replace(/\u202F/g, ' ')
    .replace(/[\r\n\t]+/g, ' ')
    .replace(/\s{2,}/g, ' ')
    .trim();
}

export function numbersIn(text: string): string[] {
  const base = normalize(text).replace(VPA, ' @ ');
  return base.match(NUMBER) ?? [];
}

/** Best guess for the amount: the first number after Rs / INR / ₹, else the first with decimals. */
export function guessAmountIndex(text: string): number {
  const nums = numbersIn(text);
  const base = normalize(text).replace(VPA, ' @ ');
  const tagged = /(?:rs\.?|inr|₹)\s*[:.]?\s*(\d+(?:,\d+)*(?:\.\d+)?)/i.exec(base);
  if (tagged) {
    const i = nums.indexOf(tagged[1]);
    if (i >= 0) return i;
  }
  const dec = nums.findIndex((n) => n.includes('.'));
  return dec >= 0 ? dec : 0;
}

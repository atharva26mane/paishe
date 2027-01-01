import { readdirSync, readFileSync, statSync } from 'fs';
import { join, relative } from 'path';

const SRC = join(__dirname, '../..');

function files(dir: string): string[] {
  return readdirSync(dir).flatMap((n) => {
    const p = join(dir, n);
    if (statSync(p).isDirectory()) return n === '__tests__' ? [] : files(p);
    return /\.tsx?$/.test(n) ? [p] : [];
  });
}

const all = files(SRC).map((p) => ({ name: relative(SRC, p).replace(/\\/g, '/'), text: readFileSync(p, 'utf8') }));

describe('rules for every screen', () => {
  it('reads payments from the payments view, so deleted and joined ones never show or count', () => {
    // these two look behind the view on purpose: to follow a join, and to show both sides of a question
    const allowed = ['lib/db.ts', 'lib/review.ts', 'lib/alerts.ts'];
    const bad = all.filter((f) => /\b(FROM|JOIN)\s+transactions\b/i.test(f.text) && !allowed.includes(f.name));
    expect(bad.map((f) => f.name)).toEqual([]);
  });

  it('never cuts a payment list short', () => {
    const bad = all.filter((f) => /\blimit:\s*\d/.test(f.text) || /LIMIT (\d{3,})/.test(f.text));
    expect(bad.map((f) => f.name)).toEqual([]);
  });

  it('uses no network', () => {
    const bad = all.filter((f) => /\bfetch\(|XMLHttpRequest|WebSocket|https?:\/\//.test(f.text));
    expect(bad.map((f) => f.name)).toEqual([]);
  });
});

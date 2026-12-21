import { backupFileName, readBackup, restoreStatements } from '../backup';

jest.mock('../native', () => ({ __esModule: true, default: { schemaVersion: () => 1, dbQuery: jest.fn() } }));

const good = JSON.stringify({
  app: 'paishe',
  kind: 'backup',
  schemaVersion: 1,
  exportedAt: '2026-12-21T00:00:00Z',
  tables: {
    transactions: [
      { id: 1, type: 'DEBIT', amount_paise: 4500, occurred_at: 1000, evil: 'x' },
      { id: 2, type: 'CREDIT', amount_paise: 100, occurred_at: 5000 },
    ],
    settings: [{ key: 'theme', value: 'dark' }],
  },
});

describe('backup', () => {
  it('names the file paishe-backup-YYYY-MM-DD.json', () => {
    expect(backupFileName(new Date(2026, 11, 1))).toBe('paishe-backup-2026-12-01.json');
  });
  it('summarises a backup', () => {
    const { summary } = readBackup(good, 1);
    expect(summary).toEqual({ transactions: 2, from: 1000, to: 5000, schemaVersion: 1 });
  });
  it('rejects non-backups and newer backups', () => {
    expect(() => readBackup('hello', 1)).toThrow('not a Paishe backup');
    expect(() => readBackup('{"app":"x"}', 1)).toThrow('not a Paishe backup');
    expect(() => readBackup(good.replace('"schemaVersion":1', '"schemaVersion":9'), 1)).toThrow('newer Paishe');
  });
  it('only restores known columns and clears tables first', () => {
    const { backup } = readBackup(good, 1);
    const s = restoreStatements(backup);
    expect(s[0].sql).toBe('DELETE FROM categories');
    const tx = s.filter((x) => x.sql.startsWith('INSERT INTO transactions'));
    expect(tx.length).toBe(2);
    expect(tx[0].sql).toBe('INSERT INTO transactions(id,type,amount_paise,occurred_at) VALUES(?,?,?,?)');
    expect(tx[0].sql).not.toContain('evil');
  });
});

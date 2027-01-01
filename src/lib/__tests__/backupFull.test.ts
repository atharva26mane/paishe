import { readFileSync } from 'fs';
import { join } from 'path';

import { assertComplete, Backup, BACKUP_TABLES, buildBackup, readBackup, restoreBackup, restoreStatements } from '../backup';
import PaisheNative from '../native';

jest.mock('../native', () => ({
  __esModule: true,
  default: { schemaVersion: () => 4, dbSnapshot: jest.fn(), restoreBackup: jest.fn() },
}));

const native = PaisheNative as unknown as { dbSnapshot: jest.Mock; restoreBackup: jest.Mock };

const full = (schemaVersion: number, tables: string[]): Backup => ({
  app: 'paishe',
  kind: 'backup',
  schemaVersion,
  exportedAt: '',
  tables: Object.fromEntries(tables.map((t) => [t, []])),
});

const V1 = ['categories', 'transactions', 'owed', 'owed_payments', 'unrecognized', 'settings', 'reports'];

/** Every table and its columns, read from the Kotlin schema, so a new column can't be forgotten in backups. */
function schemaTables(): Record<string, string[]> {
  const kt = readFileSync(join(__dirname, '../../../modules/paishe-native/android/src/main/java/expo/modules/paishenative/history/Schema.kt'), 'utf8');
  const out: Record<string, string[]> = {};
  for (const m of kt.matchAll(/CREATE TABLE (?:IF NOT EXISTS )?(\w+) \(([\s\S]*?)\)(?:"|\n\s*""")/g)) {
    const name = m[1].replace(/_v2$/, '');
    // one column per line or per comma, without what is inside brackets
    let body = m[2];
    while (/\([^()]*\)/.test(body)) body = body.replace(/\([^()]*\)/g, '');
    out[name] = body
      .split(',')
      .map((c) => c.trim().split(/\s+/)[0])
      .filter((c) => c && !/^(UNIQUE|PRIMARY|CHECK)$/.test(c));
  }
  for (const m of kt.matchAll(/ALTER TABLE (\w+) ADD COLUMN (\w+)/g)) out[m[1]].push(m[2]);
  return out;
}

describe('backup of everything', () => {
  it('has every table and column of the database', () => {
    const schema = schemaTables();
    expect(Object.keys(schema).length).toBeGreaterThan(18);
    for (const [name, cols] of Object.entries(schema)) {
      if (name === 'seen_messages' || name === 'import_staging') continue; // see Restore.kt
      expect([name, (BACKUP_TABLES[name] ?? []).filter((c) => c !== 'rowid').sort()]).toEqual([name, [...cols].sort()]);
    }
  });

  it('is read in one go, with the numbers already used', async () => {
    native.dbSnapshot.mockImplementation(async (sql: string[]) => sql.map((s) => (s.includes('sqlite_sequence') ? [{ name: 'transactions', seq: 9 }, { name: 'import_staging', seq: 5 }] : [])));
    const b = await buildBackup();
    expect(native.dbSnapshot).toHaveBeenCalledTimes(1);
    expect(b.schemaVersion).toBe(4);
    expect(b.sequences).toEqual({ transactions: 9 });
    expect(Object.keys(b.tables).sort()).toEqual(Object.keys(BACKUP_TABLES).sort());
  });
});

describe('restore', () => {
  it('only touches tables the backup version had', () => {
    const touched = restoreStatements(full(1, V1)).map((s) => s.sql);
    expect(touched).toEqual(V1.map((t) => `DELETE FROM ${t}`));
    expect(restoreStatements(full(3, [])).some((s) => s.sql.includes('evidence'))).toBe(false);
    expect(restoreStatements(full(4, [])).some((s) => s.sql === 'DELETE FROM evidence')).toBe(true);
  });

  it('refuses a file with parts missing, and then does not touch the data', async () => {
    expect(() => readBackup(JSON.stringify({ app: 'paishe', kind: 'backup', schemaVersion: 3, tables: {} }), 4)).toThrow('damaged');
    expect(() => readBackup(JSON.stringify({ app: 'paishe', kind: 'backup', schemaVersion: 3, tables: null }), 4)).toThrow('not a Paishe backup');
    expect(() => assertComplete(full(1, V1))).not.toThrow();
    const partly = full(2, V1);
    expect(() => assertComplete(partly)).toThrow('scanned_sms');
    await expect(restoreBackup(partly)).rejects.toThrow('damaged');
    expect(native.restoreBackup).not.toHaveBeenCalled();
  });

  it('hands the backup to the native side with its own version', async () => {
    const b = full(1, V1);
    b.tables.transactions = [{ id: 1, type: 'DEBIT', amount_paise: 4500, evil: 'x' }];
    await restoreBackup(b);
    const [version, statements] = native.restoreBackup.mock.calls[0];
    expect(version).toBe(1);
    expect(statements[statements.length - 1]).toEqual({ sql: 'INSERT INTO transactions(id,type,amount_paise) VALUES(?,?,?)', args: [1, 'DEBIT', 4500] });
  });
});

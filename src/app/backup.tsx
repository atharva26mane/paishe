import { Directory, File } from 'expo-file-system';
import React, { useState } from 'react';
import { Alert, ToastAndroid } from 'react-native';

import { Btn, Card, Screen, Section, T } from '../components/ui';
import { Backup, BackupSummary, backupFileName, buildBackup, readBackup, restoreStatements } from '../lib/backup';
import { batch } from '../lib/db';
import { dayLabel } from '../lib/dates';
import PaisheNative from '../lib/native';
import { useTheme } from '../lib/theme';

export default function BackupScreen() {
  const { c } = useTheme();
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState('');
  const [pending, setPending] = useState<{ backup: Backup; summary: BackupSummary } | null>(null);

  async function exportBackup() {
    setMsg('');
    setBusy(true);
    try {
      const dir = await Directory.pickDirectoryAsync();
      const b = await buildBackup();
      const name = backupFileName();
      const f = dir.createFile(name, 'application/json');
      await f.write(JSON.stringify(b));
      const n = b.tables.transactions?.length ?? 0;
      setMsg(`Saved ${name} with ${n} transactions.`);
      ToastAndroid.show('Backup saved', ToastAndroid.SHORT);
    } catch (e) {
      const s = String(e);
      if (!/cancel/i.test(s)) setMsg(`Backup failed: ${s}`);
    } finally {
      setBusy(false);
    }
  }

  async function pickImport() {
    setMsg('');
    try {
      const r = await File.pickFileAsync({ mimeTypes: ['application/json', 'text/plain', '*/*'] });
      if (r.canceled || !r.result) return;
      const text = await r.result.text();
      setPending(readBackup(text, PaisheNative.schemaVersion()));
    } catch (e) {
      setMsg(String(e instanceof Error ? e.message : e));
    }
  }

  function confirmImport() {
    if (!pending) return;
    Alert.alert('Replace all your data?', 'Everything in Paishe now will be deleted and replaced by this backup.', [
      { text: 'Cancel', style: 'cancel' },
      {
        text: 'Continue',
        style: 'destructive',
        onPress: () =>
          Alert.alert('Are you sure?', 'This cannot be undone. Export a backup first if you are not sure.', [
            { text: 'Cancel', style: 'cancel' },
            {
              text: 'Yes, replace',
              style: 'destructive',
              onPress: async () => {
                setBusy(true);
                try {
                  await batch(restoreStatements(pending.backup));
                  await PaisheNative.rescheduleReminders();
                  setMsg(`Restored ${pending.summary.transactions} transactions.`);
                  setPending(null);
                } catch (e) {
                  setMsg(`Import failed, nothing was changed: ${String(e)}`);
                } finally {
                  setBusy(false);
                }
              },
            },
          ]),
      },
    ]);
  }

  return (
    <Screen>
      <Section title="Export" />
      <Card>
        <T size={14}>Saves everything (payments, categories, money owed, reports, settings) as one file in a folder you pick.</T>
        <Btn title="Export backup" primary onPress={exportBackup} disabled={busy} style={{ marginTop: 8 }} />
      </Card>
      <Section title="Import" />
      <Card>
        <T size={14}>Pick a Paishe backup file. You&apos;ll see what&apos;s in it before anything changes.</T>
        <Btn title="Pick backup file" onPress={pickImport} disabled={busy} style={{ marginTop: 8 }} />
      </Card>
      {pending ? (
        <Card>
          <T bold>Backup contents</T>
          <T>{pending.summary.transactions} transactions</T>
          {pending.summary.from != null && pending.summary.to != null ? (
            <T>
              From {dayLabel(pending.summary.from)} to {dayLabel(pending.summary.to)}
            </T>
          ) : null}
          <Btn title="Replace my data with this" danger onPress={confirmImport} disabled={busy} style={{ marginTop: 8 }} />
          <Btn title="Cancel" onPress={() => setPending(null)} style={{ marginTop: 8 }} />
        </Card>
      ) : null}
      {msg ? <T bold color={/failed|not/i.test(msg) ? c.danger : c.credit}>{msg}</T> : null}
    </Screen>
  );
}

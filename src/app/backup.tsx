import { File } from 'expo-file-system';
import { useLocalSearchParams } from 'expo-router';
import React, { useState } from 'react';
import { Alert, ToastAndroid } from 'react-native';

import { Btn, Card, Screen, Section, T } from '../components/ui';
import { assertComplete, Backup, BackupSummary, backupFileName, buildBackup, readBackup, restoreBackup } from '../lib/backup';
import { getSetting } from '../lib/db';
import { dayLabel, time12 } from '../lib/dates';
import { saveTextFile } from '../lib/files';
import PaisheNative from '../lib/native';
import { useTheme } from '../lib/theme';

/** A backup can switch the fingerprint lock on: hide the recent-apps picture from now on, not from the next start. */
function followLock() {
  getSetting('lock_enabled')
    .then((v) => PaisheNative.hideInRecents(v === '1'))
    .catch(() => {});
}

export default function BackupScreen() {
  const { c } = useTheme();
  // opened from Settings → Check for update ("Back up first")
  const { from } = useLocalSearchParams<{ from?: string }>();
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState('');
  const [failed, setFailed] = useState(false);
  const [restoredAt, setRestoredAt] = useState(() => PaisheNative.lastRestoreAt());

  function say(text: string, problem = false) {
    setMsg(text);
    setFailed(problem);
  }
  const [pending, setPending] = useState<{ backup: Backup; summary: BackupSummary } | null>(null);

  async function exportBackup() {
    setMsg('');
    setBusy(true);
    try {
      const b = await buildBackup();
      const name = backupFileName();
      if (!(await saveTextFile(name, 'application/json', JSON.stringify(b)))) return;
      say(`Saved ${name} with ${readBackup(JSON.stringify(b), b.schemaVersion).summary.transactions} payments.`);
      ToastAndroid.show('Backup saved', ToastAndroid.SHORT);
    } catch (e) {
      say(`Backup failed: ${String(e)}`, true);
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
      const b = readBackup(text, PaisheNative.schemaVersion());
      assertComplete(b.backup);
      setPending(b);
    } catch (e) {
      say(String(e instanceof Error ? e.message : e), true);
    }
  }

  function confirmImport() {
    if (!pending) return;
    Alert.alert('Replace all your data?', 'Everything in Paishe now will be replaced by this backup.', [
      { text: 'Cancel', style: 'cancel' },
      {
        text: 'Continue',
        style: 'destructive',
        onPress: () =>
          Alert.alert('Are you sure?', 'Paishe keeps a copy of what is there now on this phone, so you can go back. To be extra safe, export a backup first.', [
            { text: 'Cancel', style: 'cancel' },
            {
              text: 'Yes, replace',
              style: 'destructive',
              onPress: async () => {
                setBusy(true);
                try {
                  await restoreBackup(pending.backup);
                  followLock();
                  setRestoredAt(PaisheNative.lastRestoreAt());
                  say(`Restored ${pending.summary.transactions} payments.`);
                  setPending(null);
                } catch (e) {
                  say(`Import failed, nothing was changed: ${String(e instanceof Error ? e.message : e)}`, true);
                } finally {
                  setBusy(false);
                }
              },
            },
          ]),
      },
    ]);
  }

  function goBack() {
    Alert.alert('Go back to before the last restore?', 'Everything in Paishe now will be replaced by what was there before. This can be undone the same way.', [
      { text: 'Cancel', style: 'cancel' },
      {
        text: 'Go back',
        style: 'destructive',
        onPress: async () => {
          setBusy(true);
          try {
            await PaisheNative.undoRestore();
            followLock();
            setRestoredAt(PaisheNative.lastRestoreAt());
            say('Your data from before the restore is back.');
          } catch (e) {
            say(`Could not go back, nothing was changed: ${String(e instanceof Error ? e.message : e)}`, true);
          } finally {
            setBusy(false);
          }
        },
      },
    ]);
  }

  return (
    <Screen>
      {from === 'update' ? (
        <Card style={{ backgroundColor: c.warnBg, borderColor: c.warnBg }}>
          <T color={c.warnText} size={14}>
            Before updating: tap Export backup and save the file. Then go back to Settings and tap Check for update again.
          </T>
        </Card>
      ) : null}
      <Section title="Export" />
      <Card>
        <T size={14}>Saves everything (payments, original alerts, categories, money owed, reports, settings) as one file in a folder you pick. The file is not locked: anyone who has it can read it.</T>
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
          <T>{pending.summary.transactions} payments (deleted and joined ones included)</T>
          {pending.summary.from != null && pending.summary.to != null ? (
            <T>
              From {dayLabel(pending.summary.from)} to {dayLabel(pending.summary.to)}
            </T>
          ) : null}
          <Btn title="Replace my data with this" danger onPress={confirmImport} disabled={busy} style={{ marginTop: 8 }} />
          <Btn title="Cancel" onPress={() => setPending(null)} style={{ marginTop: 8 }} />
        </Card>
      ) : null}
      {restoredAt ? (
        <Card>
          <T size={14}>
            Last restore: {dayLabel(restoredAt)}, {time12(restoredAt)}. What was in Paishe before it is still on this phone.
          </T>
          <Btn title="Go back to before it" onPress={goBack} disabled={busy} style={{ marginTop: 8 }} />
        </Card>
      ) : null}
      {msg ? <T bold color={failed ? c.danger : c.credit}>{msg}</T> : null}
    </Screen>
  );
}

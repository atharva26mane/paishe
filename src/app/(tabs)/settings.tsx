import Constants from 'expo-constants';
import * as LocalAuthentication from 'expo-local-authentication';
import { router } from 'expo-router';
import React from 'react';
import { Alert } from 'react-native';

import { authenticate } from '../../components/LockGate';
import { Card, Chip, Chips, ListRow, Screen, Section, T } from '../../components/ui';
import { getSetting, setSetting } from '../../lib/db';
import PaisheNative from '../../lib/native';
import { ThemeMode, useTheme } from '../../lib/theme';
import { useData } from '../../lib/useData';

const REMINDER_OPTIONS: { label: string; value: string }[] = [
  { label: '15 min', value: '15' },
  { label: '30 min', value: '30' },
  { label: '60 min', value: '60' },
  { label: 'Off', value: '0' },
];

export default function SettingsScreen() {
  const { mode, setMode } = useTheme();
  const { data, reload } = useData(async () => ({
    reminder: (await getSetting('reminder_minutes')) ?? '30',
    lock: (await getSetting('lock_enabled')) === '1',
  }));

  async function toggleLock() {
    const turnOn = !data?.lock;
    if (turnOn) {
      const level = await LocalAuthentication.getEnrolledLevelAsync();
      if (level === LocalAuthentication.SecurityLevel.NONE) {
        Alert.alert('No screen lock on this phone', 'Set a fingerprint or PIN in phone Settings first.');
        return;
      }
    }
    const ok = await authenticate(turnOn ? 'Confirm to turn on the lock' : 'Confirm to turn off the lock');
    if (!ok) return;
    await setSetting('lock_enabled', turnOn ? '1' : '0');
    await PaisheNative.hideInRecents(turnOn);
    reload();
  }

  return (
    <Screen>
      <Section title="Detection" />
      <Card style={{ padding: 0, overflow: 'hidden' }}>
        <ListRow title="Setup checklist" subtitle="Permissions Paishe needs" onPress={() => router.push('/setup')} />
        <ListRow title="Watched apps" subtitle="Which UPI apps' alerts to read" onPress={() => router.push('/watched-apps')} />
        <ListRow title="My own names" subtitle="To spot transfers to your own accounts" onPress={() => router.push('/own-names')} />
        <ListRow title="Needs review" subtitle="Possible repeats, unclear messages, missing names, and payments that were joined" onPress={() => router.push('/review')} />
        <ListRow title="Alert log" subtitle="Every alert Paishe got, what it did with it, and why" onPress={() => router.push('/alert-log')} />
        <ListRow title="Pending payments" onPress={() => router.push('/pending')} />
        <ListRow title="Unrecognized messages" onPress={() => router.push('/unrecognized')} />
        <ListRow title="Scan old messages" subtitle="Add past payments from your SMS inbox, with preview and undo" onPress={() => router.push('/history-scan')} />
      </Card>

      <Section title="Money" />
      <Card style={{ padding: 0, overflow: 'hidden' }}>
        <ListRow title="Categories & sources" subtitle="Add, rename, delete, reorder" onPress={() => router.push('/categories')} />
        <ListRow title="Money owed" subtitle="Friends owe you / you owe" onPress={() => router.push('/owed')} />
        <ListRow title="Insights" subtitle="By name, month, category and bank" onPress={() => router.push('/insights')} />
        <ListRow title="Category once per name" subtitle="Names with no category yet" onPress={() => router.push('/name-categories')} />
        <ListRow title="Join names" subtitle="SWIGGY and Swiggy Ltd as one name (you confirm)" onPress={() => router.push('/name-joins')} />
        <ListRow
          title="Import statement"
          subtitle="PhonePe or Google Pay file (PDF, Excel, CSV)"
          onPress={() => router.push('/statement-import')}
        />
      </Card>

      <Section title="Reminder for pending payments" />
      <Card>
        <T sub size={13} style={{ marginBottom: 6 }}>
          One reminder if a payment still has no details after:
        </T>
        <Chips>
          {REMINDER_OPTIONS.map((o) => (
            <Chip
              key={o.value}
              label={o.label}
              selected={(data?.reminder ?? '30') === o.value}
              onPress={async () => {
                await setSetting('reminder_minutes', o.value);
                await PaisheNative.rescheduleReminders();
                reload();
              }}
            />
          ))}
        </Chips>
      </Card>

      <Section title="Theme" />
      <Card>
        <Chips>
          {(['system', 'dark', 'light'] as ThemeMode[]).map((m) => (
            <Chip key={m} label={m === 'system' ? 'System' : m === 'dark' ? 'Dark' : 'Light'} selected={mode === m} onPress={() => setMode(m)} />
          ))}
        </Chips>
      </Card>

      <Section title="Security & backup" />
      <Card style={{ padding: 0, overflow: 'hidden' }}>
        <ListRow
          title={`Fingerprint lock: ${data?.lock ? 'ON' : 'OFF'}`}
          subtitle="Asks on open and after 1 minute away. The payment popup never asks."
          onPress={toggleLock}
        />
        <ListRow title="Backup" subtitle="Export / import one file" onPress={() => router.push('/backup')} />
      </Card>

      <Section title="Tools" />
      <Card style={{ padding: 0, overflow: 'hidden' }}>
        <ListRow title="Test tools" subtitle="Simulate an SMS or UPI alert" onPress={() => router.push('/test-tools')} />
      </Card>
      <T sub size={12} style={{ marginTop: 8 }}>
        Paishe {Constants.expoConfig?.version ?? ''} · offline · data schema v{PaisheNative.schemaVersion()}
      </T>
    </Screen>
  );
}

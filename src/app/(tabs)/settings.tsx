import { router } from 'expo-router';
import React from 'react';

import { Card, Chip, Chips, ListRow, Screen, Section, T } from '../../components/ui';
import { getSetting, setSetting } from '../../lib/db';
import PaisheNative from '../../lib/native';
import { useData } from '../../lib/useData';

const REMINDER_OPTIONS: { label: string; value: string }[] = [
  { label: '15 min', value: '15' },
  { label: '30 min', value: '30' },
  { label: '60 min', value: '60' },
  { label: 'Off', value: '0' },
];

export default function SettingsScreen() {
  const { data: reminder, reload } = useData(() => getSetting('reminder_minutes'));

  return (
    <Screen>
      <Section title="Detection" />
      <Card style={{ padding: 0, overflow: 'hidden' }}>
        <ListRow title="Setup checklist" subtitle="Permissions Paishe needs" onPress={() => router.push('/setup')} />
        <ListRow title="Watched apps" subtitle="Which UPI apps' alerts to read" onPress={() => router.push('/watched-apps')} />
        <ListRow title="My own names" subtitle="To spot transfers to your own accounts" onPress={() => router.push('/own-names')} />
        <ListRow title="Pending payments" onPress={() => router.push('/pending')} />
        <ListRow title="Unrecognized messages" onPress={() => router.push('/unrecognized')} />
      </Card>

      <Section title="Money" />
      <Card style={{ padding: 0, overflow: 'hidden' }}>
        <ListRow title="Categories & sources" subtitle="Add, rename, delete, reorder" onPress={() => router.push('/categories')} />
        <ListRow title="Money owed" subtitle="Friends owe you / you owe" onPress={() => router.push('/owed')} />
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
              selected={(reminder ?? '30') === o.value}
              onPress={async () => {
                await setSetting('reminder_minutes', o.value);
                await PaisheNative.rescheduleReminders();
                reload();
              }}
            />
          ))}
        </Chips>
      </Card>

      <Section title="Tools" />
      <Card style={{ padding: 0, overflow: 'hidden' }}>
        <ListRow title="Test tools" subtitle="Simulate an SMS or UPI alert" onPress={() => router.push('/test-tools')} />
      </Card>
    </Screen>
  );
}

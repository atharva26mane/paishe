import { router } from 'expo-router';
import React from 'react';

import { Card, ListRow, Screen } from '../../components/ui';

export default function SettingsScreen() {
  return (
    <Screen>
      <Card style={{ padding: 0, overflow: 'hidden' }}>
        <ListRow title="Setup checklist" subtitle="Permissions Paishe needs" onPress={() => router.push('/setup')} />
        <ListRow title="Pending payments" onPress={() => router.push('/pending')} />
        <ListRow title="Test tools" subtitle="Simulate an SMS or UPI alert" onPress={() => router.push('/test-tools')} />
      </Card>
    </Screen>
  );
}

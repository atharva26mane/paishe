import { router } from 'expo-router';
import React from 'react';

import { Btn, Card, ListRow, Screen, T } from '../../components/ui';
import { q } from '../../lib/db';
import { dayLabel, time12 } from '../../lib/dates';
import { useData } from '../../lib/useData';

type R = { id: number; period_from: string | null; period_to: string | null; pasted_at: number };

export default function Reports() {
  const { data } = useData(() => q<R>('SELECT id, period_from, period_to, pasted_at FROM reports ORDER BY pasted_at DESC'));
  return (
    <Screen>
      <Btn title="Paste AI reply" primary onPress={() => router.push('/ai-paste')} style={{ marginBottom: 10 }} />
      {(data ?? []).length === 0 ? <T sub>No reports yet. Use Copy for AI on Home, then paste the AI&apos;s reply.</T> : null}
      <Card style={{ padding: 0, overflow: 'hidden' }}>
        {(data ?? []).map((r) => (
          <ListRow
            key={r.id}
            title={r.period_from ? `${r.period_from} to ${r.period_to}` : 'Report'}
            subtitle={`Pasted ${dayLabel(r.pasted_at)}, ${time12(r.pasted_at)}`}
            onPress={() => router.push(`/report/${r.id}`)}
          />
        ))}
      </Card>
    </Screen>
  );
}

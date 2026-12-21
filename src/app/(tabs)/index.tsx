import { router } from 'expo-router';
import React from 'react';
import { View } from 'react-native';

import { Banner, Btn, Card, ListRow, Row, Screen, T } from '../../components/ui';
import { counts, owedTotals, totals } from '../../lib/db';
import { monthName, monthRange } from '../../lib/dates';
import { formatMoney } from '../../lib/money';
import { getStatus, missingCount } from '../../lib/setup';
import { useTheme } from '../../lib/theme';
import { useData } from '../../lib/useData';

function Stat({ label, value, color }: { label: string; value: number; color?: string }) {
  return (
    <View style={{ flex: 1 }}>
      <T sub size={13}>{label}</T>
      <T bold size={18} color={color}>{formatMoney(value)}</T>
    </View>
  );
}

export default function Home() {
  const { c } = useTheme();
  const { data } = useData(async () => {
    const r = monthRange();
    const [t, n, o] = await Promise.all([totals(r.from, r.to), counts(), owedTotals()]);
    let missing = 0;
    try {
      missing = missingCount(getStatus());
    } catch {}
    return { t, n, o, missing };
  });

  return (
    <Screen>
      {data && data.missing > 0 ? (
        <Banner text={`⚠ ${data.missing} permission${data.missing > 1 ? 's' : ''} missing. Tap to open the setup checklist.`} onPress={() => router.push('/setup')} />
      ) : null}
      <Card>
        <T bold size={16} style={{ marginBottom: 8 }}>{monthName()}</T>
        <Row>
          <Stat label="Spent" value={data?.t.spent ?? 0} color={c.debit} />
          <Stat label="Earned" value={data?.t.earned ?? 0} color={c.credit} />
        </Row>
        <Row style={{ marginTop: 10 }}>
          <Stat label="Refunds" value={data?.t.refunds ?? 0} color={c.refund} />
          <Stat label="Kept" value={data?.t.kept ?? 0} />
        </Row>
      </Card>
      <Btn title="Copy for AI" primary onPress={() => router.push('/ai-copy')} style={{ paddingVertical: 16, marginBottom: 8 }} />
      <Btn title="Paste AI reply" onPress={() => router.push('/ai-paste')} style={{ paddingVertical: 16, marginBottom: 10 }} />
      <Card style={{ padding: 0, overflow: 'hidden' }}>
        <ListRow title={`Pending: ${data?.n.pending ?? 0}`} subtitle="Payments waiting for details" onPress={() => router.push('/pending')} />
        <ListRow title={`Unrecognized: ${data?.n.unrecognized ?? 0}`} subtitle="Money messages Paishe wasn't sure about" onPress={() => router.push('/unrecognized')} />
        <ListRow title={`Others owe you: ${formatMoney(data?.o.theyOwe ?? 0)}`} subtitle={`You owe others: ${formatMoney(data?.o.iOwe ?? 0)}`} onPress={() => router.push('/owed')} />
      </Card>
    </Screen>
  );
}

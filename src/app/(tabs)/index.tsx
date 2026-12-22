import { router } from 'expo-router';
import React, { useEffect } from 'react';
import { View } from 'react-native';

import { Banner, Btn, Card, ListRow, Row, Screen, T } from '../../components/ui';
import { counts, getSetting, owedTotals, q, setSetting, totals } from '../../lib/db';
import { monthName, monthRange } from '../../lib/dates';
import { formatMoney } from '../../lib/money';
import PaisheNative from '../../lib/native';
import { ImportRow, startScan } from '../../lib/scan';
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
  const { data, reload } = useData(async () => {
    const r = monthRange();
    const [t, n, o] = await Promise.all([totals(r.from, r.to), counts(), owedTotals()]);
    let missing = 0;
    try {
      missing = missingCount(getStatus());
    } catch {}
    const scan = await q<ImportRow>("SELECT * FROM imports ORDER BY id DESC LIMIT 1");
    const offer = scan.length === 0 && (await getSetting('history_offer')) !== 'done';
    return { t, n, o, missing, scan: scan[0] ?? null, offer };
  });

  // an unfinished old-messages scan continues when the app opens
  useEffect(() => {
    PaisheNative.scanResume().catch(() => {});
  }, []);

  return (
    <Screen>
      {data && data.missing > 0 ? (
        <Banner text={`⚠ ${data.missing} permission${data.missing > 1 ? 's' : ''} missing. Tap to open the setup checklist.`} onPress={() => router.push('/setup')} />
      ) : null}
      {data?.scan?.status === 'SCANNING' ? (
        <Banner
          text={`Reading old messages: ${data.scan.checked.toLocaleString('en-IN')} of ${data.scan.total_estimate.toLocaleString('en-IN')}. Tap to see.`}
          onPress={() => router.push('/history-scan')}
        />
      ) : null}
      {data?.scan?.status === 'READY' ? (
        <Banner text="Old messages are read. Tap to check them before saving." onPress={() => router.push('/history-scan')} />
      ) : null}
      {data?.offer ? (
        <Card>
          <T bold>Add your old payments?</T>
          <T size={14} style={{ marginTop: 4 }}>
            Paishe can read your old bank SMS once, offline, and show you what it found before saving. No popups for old
            messages. Personal chats are skipped.
          </T>
          <Row style={{ gap: 8, marginTop: 8 }}>
            <Btn title="Scan old messages" primary small onPress={() => startScan().then((ok) => ok && router.push('/history-scan'))} />
            <Btn title="Not now" small onPress={() => setSetting('history_offer', 'done').then(reload)} />
          </Row>
        </Card>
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
        <ListRow title="Insights" subtitle="Spent and earned by name, month, category, bank" onPress={() => router.push('/insights')} />
        <ListRow title={`Pending: ${data?.n.pending ?? 0}`} subtitle="Payments waiting for details" onPress={() => router.push('/pending')} />
        <ListRow title={`Unrecognized: ${data?.n.unrecognized ?? 0}`} subtitle="Money messages Paishe wasn't sure about" onPress={() => router.push('/unrecognized')} />
        <ListRow title={`Others owe you: ${formatMoney(data?.o.theyOwe ?? 0)}`} subtitle={`You owe others: ${formatMoney(data?.o.iOwe ?? 0)}`} onPress={() => router.push('/owed')} />
      </Card>
    </Screen>
  );
}

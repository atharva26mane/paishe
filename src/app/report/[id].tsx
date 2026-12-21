import { router, useLocalSearchParams } from 'expo-router';
import React from 'react';
import { Alert } from 'react-native';

import { Bars } from '../../components/Bars';
import { Btn, Card, Screen, Section, T } from '../../components/ui';
import { q1, run } from '../../lib/db';
import { formatMoney } from '../../lib/money';
import { useTheme } from '../../lib/theme';
import { useData } from '../../lib/useData';

type Data = {
  totals: { spent: number | null; earned: number | null; refunds: number | null; kept: number | null };
  cats: { name: string; amount: number }[];
  tips: string[];
  owed: { friend: string; amount: number }[];
  iowe?: { friend: string; amount: number }[];
  applied?: number;
};

export default function ReportScreen() {
  const { id } = useLocalSearchParams<{ id: string }>();
  const { c } = useTheme();
  const { data } = useData(
    () => q1<{ period_from: string | null; period_to: string | null; data_json: string }>('SELECT period_from, period_to, data_json FROM reports WHERE id=?', [Number(id)]),
    [id],
  );
  if (data === undefined) return <Screen><T>Loading…</T></Screen>;
  if (data === null) return <Screen><T>Report not found.</T></Screen>;
  let d: Data;
  try {
    d = JSON.parse(data.data_json) as Data;
  } catch {
    return <Screen><T>Could not read this report.</T></Screen>;
  }
  const max = Math.max(1, ...d.cats.map((x) => x.amount));
  const m = (v: number | null) => (v == null ? '—' : formatMoney(v));
  return (
    <Screen>
      <Card>
        <T bold size={16}>{data.period_from ? `${data.period_from} to ${data.period_to}` : 'Report'}</T>
        <T color={c.debit}>Spent: {m(d.totals.spent)}</T>
        <T color={c.credit}>Earned: {m(d.totals.earned)}</T>
        <T color={c.refund}>Refunds: {m(d.totals.refunds)}</T>
        <T bold>Kept: {m(d.totals.kept)}</T>
        {d.applied != null ? <T sub size={13}>{d.applied} category changes applied</T> : null}
      </Card>
      {d.cats.length ? (
        <>
          <Section title="By category" />
          <Card>
            <Bars items={[...d.cats].sort((a, b) => b.amount - a.amount).map((x) => ({ label: x.name, value: x.amount }))} max={max} />
          </Card>
        </>
      ) : null}
      {d.tips.length ? (
        <>
          <Section title="Tips" />
          <Card>
            {d.tips.map((t, i) => (
              <T key={i} style={{ marginBottom: 4 }}>• {t}</T>
            ))}
          </Card>
        </>
      ) : null}
      {d.owed.length || d.iowe?.length ? (
        <>
          <Section title="Money owed" />
          <Card>
            {d.owed.map((o, i) => (
              <T key={`o${i}`}>{o.friend} owes you {formatMoney(o.amount)}</T>
            ))}
            {(d.iowe ?? []).map((o, i) => (
              <T key={`i${i}`}>You owe {o.friend} {formatMoney(o.amount)}</T>
            ))}
          </Card>
        </>
      ) : null}
      <Btn
        title="Delete report"
        danger
        style={{ marginTop: 10 }}
        onPress={() =>
          Alert.alert('Delete this report?', 'Your transactions stay as they are.', [
            { text: 'Cancel', style: 'cancel' },
            {
              text: 'Delete',
              style: 'destructive',
              onPress: async () => {
                await run('DELETE FROM reports WHERE id=?', [Number(id)]);
                router.back();
              },
            },
          ])
        }
      />
    </Screen>
  );
}

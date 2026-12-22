import { Stack, useLocalSearchParams } from 'expo-router';
import React from 'react';

import { TxList } from '../components/TxList';
import { Tx, TX_SELECT, q } from '../lib/db';
import { txsOfGroup, View } from '../lib/insights';
import { loadInsightTxs } from '../lib/insightsData';
import { useData } from '../lib/useData';

/** The payments behind one Insights row. Tap a payment to see it and its original SMS. */
export default function InsightsList() {
  const p = useLocalSearchParams<{ view: View; key: string; title?: string; from?: string; to?: string; q?: string; all?: string }>();
  const from = p.all ? 0 : Number(p.from ?? 0);
  const to = p.all ? 8_640_000_000_000_000 : Number(p.to ?? 8_640_000_000_000_000);
  const { data } = useData(async () => {
    const all = await loadInsightTxs(from, to);
    // "choose per payment" from the names screen: every payment of that name, left-out ones too
    const picked = p.all
      ? all.filter((t) => (t.eff_key ?? '') === p.key)
      : txsOfGroup(all, p.view, p.key, p.q ?? '');
    if (!picked.length) return [];
    const ids = picked.map((t) => t.id);
    const rows: Tx[] = [];
    for (let i = 0; i < ids.length; i += 500) {
      const part = ids.slice(i, i + 500);
      rows.push(...(await q<Tx>(`${TX_SELECT} WHERE t.id IN (${part.map(() => '?').join(',')})`, part)));
    }
    return rows.sort((a, b) => b.occurred_at - a.occurred_at || b.id - a.id);
  }, [p.view, p.key, from, to, p.q, p.all]);

  return (
    <>
      <Stack.Screen options={{ title: p.title ?? 'Payments' }} />
      <TxList txs={data ?? []} empty="No payments here." />
    </>
  );
}

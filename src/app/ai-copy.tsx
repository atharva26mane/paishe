import { router } from 'expo-router';
import React, { useState } from 'react';
import { ToastAndroid, View } from 'react-native';

import { Btn, Card, Chip, Chips, Field, Row, Screen, T } from '../components/ui';
import { buildCopyText, CopyTx } from '../lib/ai';
import { categories, dues, listTransactions, q, setSetting } from '../lib/db';
import { endOfDay, monthRange, parseYmd, startOfDay, weekRange, ymd } from '../lib/dates';
import PaisheNative from '../lib/native';
import { useTheme } from '../lib/theme';

type Period = 'today' | 'week' | 'month' | 'custom';

export default function AiCopy() {
  const { c } = useTheme();
  const [period, setPeriod] = useState<Period>('month');
  const [from, setFrom] = useState(ymd(new Date(new Date().getFullYear(), new Date().getMonth(), 1)));
  const [to, setTo] = useState(ymd(new Date()));
  const [err, setErr] = useState('');

  function range(): { from: number; to: number } | null {
    const now = new Date();
    if (period === 'today') return { from: startOfDay(now), to: endOfDay(now) };
    if (period === 'week') return weekRange(now);
    if (period === 'month') return monthRange(now);
    const f = parseYmd(from);
    const t = parseYmd(to);
    if (f == null || t == null || f > t) return null;
    return { from: f, to: endOfDay(new Date(t)) };
  }

  async function copy() {
    setErr('');
    const r = range();
    if (!r) return setErr('Dates must be YYYY-MM-DD, and From before To');
    const [txs, cats, srcs, they, me] = await Promise.all([
      listTransactions({ from: r.from, to: r.to }),
      categories('CATEGORY'),
      categories('SOURCE'),
      dues('THEY_OWE'),
      dues('I_OWE'),
    ]);
    const splits = await q<{ origin_tx_id: number; friend: string; amount_paise: number }>(
      "SELECT origin_tx_id, friend, amount_paise FROM owed WHERE direction='THEY_OWE' AND origin_tx_id IS NOT NULL",
    );
    const byTx = new Map<number, { friend: string; amount_paise: number }[]>();
    splits.forEach((s) => byTx.set(s.origin_tx_id, [...(byTx.get(s.origin_tx_id) ?? []), s]));
    const rows: CopyTx[] = [...txs].reverse().map((t) => ({
      id: t.id,
      occurred_at: t.occurred_at,
      type: t.type,
      amount_paise: t.amount_paise,
      merchant: t.merchant,
      category_name: t.category_name,
      need_want: t.need_want,
      note: t.note,
      category_skip: t.category_skip,
      out_of_totals: t.out_of_totals,
      held: t.held,
      splits: byTx.get(t.id) ?? [],
    }));
    const text = buildCopyText({
      fromYmd: ymd(new Date(r.from)),
      toYmd: ymd(new Date(r.to)),
      categories: cats.map((x) => x.name),
      sources: srcs.map((x) => x.name),
      txs: rows,
      theyOwe: they,
      iOwe: me,
    });
    try {
      await PaisheNative.copySensitive(text);
    } catch (e) {
      return setErr(`Could not copy: ${String(e)}`);
    }
    // a reply to this copy can't be used after a later restore (see ai-paste)
    await setSetting('ai_copied_at', String(Date.now()));
    ToastAndroid.show(`Copied ${rows.length} transaction${rows.length === 1 ? '' : 's'}`, ToastAndroid.SHORT);
    router.back();
  }

  return (
    <Screen>
      <T sub size={14} style={{ marginBottom: 8 }}>
        Copies instructions + your transactions. Paste it into any AI chat, then copy the AI&apos;s whole reply and use
        &quot;Paste AI reply&quot;.
      </T>
      <Chips>
        <Chip label="Today" selected={period === 'today'} onPress={() => setPeriod('today')} />
        <Chip label="This week" selected={period === 'week'} onPress={() => setPeriod('week')} />
        <Chip label="This month" selected={period === 'month'} onPress={() => setPeriod('month')} />
        <Chip label="Custom dates" selected={period === 'custom'} onPress={() => setPeriod('custom')} />
      </Chips>
      {period === 'custom' ? (
        <Row style={{ gap: 8 }}>
          <View style={{ flex: 1 }}>
            <Field label="From" value={from} onChangeText={setFrom} placeholder="YYYY-MM-DD" />
          </View>
          <View style={{ flex: 1 }}>
            <Field label="To" value={to} onChangeText={setTo} placeholder="YYYY-MM-DD" />
          </View>
        </Row>
      ) : null}
      {err ? <T color={c.danger}>{err}</T> : null}
      <Card style={{ marginTop: 8 }}>
        <Btn title="Copy for AI" primary onPress={copy} />
      </Card>
    </Screen>
  );
}

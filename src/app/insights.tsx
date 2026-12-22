import { router } from 'expo-router';
import React, { useMemo, useState } from 'react';
import { Pressable, View } from 'react-native';

import { Card, Chip, Chips, Field, Row, Screen, T } from '../components/ui';
import { endOfDay, parseYmd, ymd } from '../lib/dates';
import { buildInsights, GroupRow, Sort, Stats, View as InsightView } from '../lib/insights';
import { loadInsightTxs } from '../lib/insightsData';
import { formatMoney } from '../lib/money';
import { useTheme } from '../lib/theme';
import { useData } from '../lib/useData';

type Period = 'month' | 'last' | '3m' | 'year' | 'all' | 'custom';

const PERIODS: { key: Period; label: string }[] = [
  { key: 'month', label: 'This month' },
  { key: 'last', label: 'Last month' },
  { key: '3m', label: '3 months' },
  { key: 'year', label: 'This year' },
  { key: 'all', label: 'All time' },
  { key: 'custom', label: 'Dates…' },
];

const VIEWS: { key: InsightView; label: string }[] = [
  { key: 'name', label: 'By name' },
  { key: 'month', label: 'By month' },
  { key: 'category', label: 'By category' },
  { key: 'bank', label: 'By bank' },
];

function periodRange(p: Period, from: string, to: string): { from: number; to: number } | null {
  const now = new Date();
  const y = now.getFullYear();
  const m = now.getMonth();
  switch (p) {
    case 'month':
      return { from: new Date(y, m, 1).getTime(), to: endOfDay(now) };
    case 'last':
      return { from: new Date(y, m - 1, 1).getTime(), to: new Date(y, m, 1).getTime() - 1 };
    case '3m':
      return { from: new Date(y, m - 2, 1).getTime(), to: endOfDay(now) };
    case 'year':
      return { from: new Date(y, 0, 1).getTime(), to: endOfDay(now) };
    case 'all':
      return { from: 0, to: 8_640_000_000_000_000 };
    case 'custom': {
      const f = parseYmd(from);
      const t = parseYmd(to);
      if (f == null || t == null || f > t) return null;
      return { from: f, to: endOfDay(new Date(t)) };
    }
  }
}

function Money({ label, v, color }: { label: string; v: number; color?: string }) {
  return (
    <View style={{ flex: 1 }}>
      <T sub size={12}>{label}</T>
      <T bold size={14} color={color}>{formatMoney(v)}</T>
    </View>
  );
}

function StatRow({ s, showKept }: { s: Stats; showKept: boolean }) {
  const { c } = useTheme();
  return (
    <>
      <Row style={{ marginTop: 4 }}>
        <Money label="Spent" v={s.spent} color={c.debit} />
        <Money label="Earned" v={s.earned} color={c.credit} />
        {showKept ? <Money label="Kept" v={s.kept} /> : <View style={{ flex: 1 }} />}
      </Row>
      {s.refunds ? <T size={13} color={c.refund} style={{ marginTop: 2 }}>Refunds {formatMoney(s.refunds)}</T> : null}
    </>
  );
}

export default function Insights() {
  const { c } = useTheme();
  const [period, setPeriod] = useState<Period>('month');
  const [from, setFrom] = useState(ymd(new Date(new Date().getFullYear(), new Date().getMonth(), 1)));
  const [to, setTo] = useState(ymd(new Date()));
  const [view, setView] = useState<InsightView>('name');
  const [sort, setSort] = useState<Sort | null>(null);
  const [search, setSearch] = useState('');

  const range = periodRange(period, from, to);
  const { data: txs } = useData(() => (range ? loadInsightTxs(range.from, range.to) : Promise.resolve([])), [range?.from, range?.to]);
  const result = useMemo(
    () => buildInsights(txs ?? [], view, { search, sort: sort ?? undefined }),
    [txs, view, search, sort],
  );
  const showKept = view === 'month' || view === 'bank';

  function open(row: GroupRow | null) {
    if (!range) return;
    router.push({
      pathname: '/insights-list',
      params: { view, key: row ? row.key : 'left-out', title: row ? row.label : 'Left out of totals', from: String(range.from), to: String(range.to), q: search },
    });
  }

  return (
    <Screen>
      <Chips>
        {PERIODS.map((p) => (
          <Chip key={p.key} label={p.label} selected={period === p.key} onPress={() => setPeriod(p.key)} />
        ))}
      </Chips>
      {period === 'custom' ? (
        <Row style={{ gap: 8 }}>
          <View style={{ flex: 1 }}>
            <Field label="From (YYYY-MM-DD)" value={from} onChangeText={setFrom} />
          </View>
          <View style={{ flex: 1 }}>
            <Field label="To (YYYY-MM-DD)" value={to} onChangeText={setTo} />
          </View>
        </Row>
      ) : null}
      {!range ? <T color={c.danger}>Dates must be YYYY-MM-DD, and From before To</T> : null}

      <Chips>
        {VIEWS.map((v) => (
          <Chip key={v.key} label={v.label} selected={view === v.key} onPress={() => { setView(v.key); setSort(null); }} />
        ))}
      </Chips>

      <Card>
        <T bold>Total · {result.total.count} payments</T>
        <StatRow s={result.total} showKept />
      </Card>

      <Field placeholder="Search by name" value={search} onChangeText={setSearch} />
      <Row style={{ marginBottom: 6 }}>
        <T sub size={13} style={{ marginRight: 8 }}>Sort:</T>
        <Chips>
          <Chip label="Amount" selected={(sort ?? (view === 'month' ? 'date' : 'amount')) === 'amount'} onPress={() => setSort('amount')} />
          <Chip label="Count" selected={sort === 'count'} onPress={() => setSort('count')} />
          {view === 'month' ? <Chip label="Date" selected={(sort ?? 'date') === 'date'} onPress={() => setSort('date')} /> : null}
        </Chips>
      </Row>

      {txs === undefined ? <T sub>Loading…</T> : null}
      {txs && result.rows.length === 0 ? <T sub>No payments in these dates.</T> : null}
      {result.rows.map((r) => (
        <Pressable key={r.key} onPress={() => open(r)}>
          {({ pressed }) => (
            <Card style={{ opacity: pressed ? 0.7 : 1 }}>
              <Row>
                <T bold style={{ flex: 1 }} numberOfLines={1}>
                  {r.label}
                </T>
                <T sub size={13}>{r.count} payment{r.count === 1 ? '' : 's'}</T>
              </Row>
              <StatRow s={r} showKept={showKept} />
            </Card>
          )}
        </Pressable>
      ))}
      {result.leftOut.length ? (
        <Pressable onPress={() => open(null)}>
          <Card>
            <T sub>
              Left out of totals: {result.leftOut.length} (self transfers, failed + reversed). Tap to see them.
            </T>
          </Card>
        </Pressable>
      ) : null}
    </Screen>
  );
}

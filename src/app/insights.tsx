import { router } from 'expo-router';
import React, { useMemo, useState } from 'react';
import { Pressable, View } from 'react-native';

import { Ledger, UnderlineTabs } from '../components/ledger';
import { Card, Chip, Chips, Field, Row, Screen, T } from '../components/ui';
import { UnderReview } from '../components/UnderReview';
import { endOfDay, monthRange, parseYmd, ymd } from '../lib/dates';
import { buildInsights, GroupRow, Sort, View as InsightView } from '../lib/insights';
import { loadInsightTxs } from '../lib/insightsData';
import { formatMoney } from '../lib/money';
import { useTheme } from '../lib/theme';
import { sumTotals } from '../lib/totals';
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
      return monthRange(now); // the whole month, exactly like Home
    case 'last':
      return monthRange(new Date(y, m - 1, 1));
    case '3m':
      return { from: new Date(y, m - 2, 1).getTime(), to: monthRange(now).to };
    case 'year':
      return { from: new Date(y, 0, 1).getTime(), to: endOfDay(new Date(y, 11, 31)) };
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

const HEAD: Record<InsightView, string> = { name: 'Name', month: 'Month', category: 'Category', bank: 'Bank' };
const SHARE_COL = 48;
const SPENT_COL = 96;

/** One table row: label with its details underneath, share of all spending, spent. */
function TableRow({ row, total, showKept, onPress }: { row: GroupRow; total: number; showKept: boolean; onPress: () => void }) {
  const { c } = useTheme();
  const extra = [
    `${row.count} payment${row.count === 1 ? '' : 's'}`,
    row.earned ? `in ${formatMoney(row.earned)}` : null,
    row.refunds ? `refunds ${formatMoney(row.refunds)}` : null,
    showKept ? `kept ${formatMoney(row.kept)}` : null,
  ]
    .filter(Boolean)
    .join(' · ');
  return (
    <Pressable
      onPress={onPress}
      style={({ pressed }) => ({
        flexDirection: 'row',
        alignItems: 'center',
        minHeight: 50,
        paddingVertical: 6,
        paddingHorizontal: 12,
        backgroundColor: pressed ? c.chip : c.card,
        borderBottomWidth: 1,
        borderBottomColor: c.border,
      })}>
      <View style={{ flex: 1, marginRight: 6 }}>
        <T semi size={14} numberOfLines={1}>{row.label}</T>
        <T sub size={12}>{extra}</T>
      </View>
      <T mono sub size={12.5} style={{ width: SHARE_COL, textAlign: 'right' }}>
        {total > 0 ? `${Math.round((row.spent * 100) / total)}%` : ''}
      </T>
      <T mono size={13.5} numberOfLines={1} style={{ width: SPENT_COL, textAlign: 'right' }}>
        {formatMoney(row.spent)}
      </T>
    </Pressable>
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
  const [morePeriods, setMorePeriods] = useState(false);

  // the dates are worked out with the data, so "This month" moves on when the month does
  const { data } = useData(async () => {
    const r = periodRange(period, from, to);
    return { range: r, txs: r ? await loadInsightTxs(r.from, r.to) : [] };
  }, [period, from, to]);
  const range = data?.range;
  const txs = data?.txs;
  const result = useMemo(
    () => buildInsights(txs ?? [], view, { search, sort: sort ?? undefined }),
    [txs, view, search, sort],
  );
  const showKept = view === 'month' || view === 'bank';

  const review = sumTotals(result.review);

  function open(key: string, title: string) {
    if (!range) return;
    router.push({
      pathname: '/insights-list',
      params: { view, key, title, from: String(range.from), to: String(range.to), q: search },
    });
  }

  const periods = morePeriods || period === 'all' || period === 'custom' ? PERIODS : PERIODS.slice(0, 4);

  return (
    <Screen>
      <Chips>
        {periods.map((p) => (
          <Chip key={p.key} label={p.label} selected={period === p.key} onPress={() => setPeriod(p.key)} />
        ))}
        {periods.length < PERIODS.length ? <Chip label="More" onPress={() => setMorePeriods(true)} /> : null}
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
      {data && !range ? <T color={c.danger}>Dates must be YYYY-MM-DD, and From before To</T> : null}

      <UnderlineTabs tabs={VIEWS} value={view} onChange={(k) => { setView(k); setSort(null); }} />

      <Row style={{ marginBottom: 6 }}>
        <T sub size={13} style={{ marginRight: 8 }}>Sort:</T>
        <Chips>
          <Chip label="Amount" selected={(sort ?? (view === 'month' ? 'date' : 'amount')) === 'amount'} onPress={() => setSort('amount')} />
          <Chip label="Count" selected={sort === 'count'} onPress={() => setSort('count')} />
          {view === 'month' ? <Chip label="Date" selected={(sort ?? 'date') === 'date'} onPress={() => setSort('date')} /> : null}
        </Chips>
      </Row>

      <Ledger>
        <Row style={{ paddingHorizontal: 12, paddingVertical: 8, borderBottomWidth: 2, borderBottomColor: c.text }}>
          <T semi sub size={11.5} style={{ flex: 1 }}>{HEAD[view]}</T>
          <T semi sub size={11.5} style={{ width: SHARE_COL, textAlign: 'right' }}>Share</T>
          <T semi sub size={11.5} style={{ width: SPENT_COL, textAlign: 'right' }}>Spent</T>
        </Row>
        {txs === undefined ? <T sub style={{ padding: 12 }}>Loading…</T> : null}
        {txs && result.rows.length === 0 ? <T sub style={{ padding: 12 }}>No payments in these dates.</T> : null}
        {result.rows.map((r) => (
          <TableRow key={r.key} row={r} total={result.total.spent} showKept={showKept} onPress={() => open(r.key, r.label)} />
        ))}
        <Row style={{ paddingHorizontal: 12, paddingVertical: 12, borderTopWidth: 2, borderTopColor: c.text }}>
          <T bold style={{ flex: 1 }}>Total · {result.total.count} payments</T>
          <T mono semi color={c.debit}>{formatMoney(result.total.spent)}</T>
        </Row>
      </Ledger>

      <Card>
        <Row style={{ justifyContent: 'space-between', flexWrap: 'wrap', gap: 6 }}>
          <T size={14}>Earned <T mono semi size={14} color={c.credit}>{formatMoney(result.total.earned)}</T></T>
          <T size={14}>Kept <T mono semi size={14}>{formatMoney(result.total.kept)}</T></T>
        </Row>
        <UnderReview totals={review} onPress={() => open('review', 'Under review')} />
        {result.total.refunds ? <T size={13} color={c.refund} style={{ marginTop: 4 }}>Refunds {formatMoney(result.total.refunds)}</T> : null}
      </Card>

      <Field placeholder="Search by name" value={search} onChangeText={setSearch} />

      {result.leftOut.length ? (
        <Pressable onPress={() => open('left-out', 'Left out of totals')}>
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

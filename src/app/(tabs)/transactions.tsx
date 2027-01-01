import { router } from 'expo-router';
import React, { useState } from 'react';
import { Pressable, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { TxList } from '../../components/TxList';
import { Btn, Chip, Chips, Field, Row, T } from '../../components/ui';
import { UnderReview } from '../../components/UnderReview';
import { categories, listTransactions, TxFilter, TxType } from '../../lib/db';
import { endOfDay, monthRange, parseYmd } from '../../lib/dates';
import { formatMoney } from '../../lib/money';
import { Fonts, useTheme } from '../../lib/theme';
import { sumTotals } from '../../lib/totals';
import { useData } from '../../lib/useData';

type RangeKey = 'month' | 'last' | 'all' | 'custom';

export default function Transactions() {
  const { c } = useTheme();
  const insets = useSafeAreaInsets();
  const [open, setOpen] = useState(false);
  const [range, setRange] = useState<RangeKey>('month');
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const [type, setType] = useState<TxType | null>(null);
  const [categoryId, setCategoryId] = useState<number | null>(null);
  const [needWant, setNeedWant] = useState<'NEED' | 'WANT' | null>(null);
  const [pendingOnly, setPendingOnly] = useState(false);

  // Worked out each time the list loads, not once: "This month" must move on when the month does.
  function filter(): TxFilter {
    let f: number | null = null;
    let t: number | null = null;
    if (range === 'month') ({ from: f, to: t } = monthRange());
    if (range === 'last') {
      const d = new Date();
      ({ from: f, to: t } = monthRange(new Date(d.getFullYear(), d.getMonth() - 1, 1)));
    }
    if (range === 'custom') {
      f = parseYmd(from);
      const tt = parseYmd(to);
      t = tt != null ? endOfDay(new Date(tt)) : null;
    }
    return { from: f, to: t, type, categoryId, needWant, pendingOnly };
  }

  const { data } = useData(() => listTransactions(filter()), [range, from, to, type, categoryId, needWant, pendingOnly]);
  const { data: cats } = useData(async () => [...(await categories('CATEGORY')), ...(await categories('SOURCE'))]);

  const active = [range !== 'month', type, categoryId, needWant, pendingOnly].filter(Boolean).length;
  const sum = sumTotals(data ?? []);

  const header = (
    <View style={{ padding: 14, paddingBottom: 10, backgroundColor: c.bg }}>
      <Row style={{ gap: 8 }}>
        <View style={{ flex: 1 }}>
          <T bold size={20} numberOfLines={1}>Transactions</T>
          <T sub size={12.5} numberOfLines={1}>
            {sum.count} payments · kept {formatMoney(sum.kept)}
          </T>
        </View>
        <Btn title={open ? 'Hide' : `Filters${active ? ` (${active})` : ''}`} small onPress={() => setOpen(!open)} style={{ minHeight: 44 }} />
        <Pressable
          accessibilityRole="button"
          accessibilityLabel="Add payment"
          onPress={() => router.push('/tx/new')}
          style={({ pressed }) => ({ opacity: pressed ? 0.6 : 1, width: 44, height: 44, borderRadius: 4, backgroundColor: c.accent, alignItems: 'center', justifyContent: 'center' })}>
          <Text style={{ color: c.onAccent, fontSize: 26, lineHeight: 30, fontFamily: Fonts.regular }}>+</Text>
        </Pressable>
      </Row>
      <T sub size={12.5} style={{ marginTop: 4 }}>
        Spent {formatMoney(sum.spent)} · Earned {formatMoney(sum.earned)}
        {sum.refunds ? ` · Refunds ${formatMoney(sum.refunds)}` : ''}
        {sum.leftOutCount ? ` · ${sum.leftOutCount} left out (self transfer, reversed)` : ''}
      </T>
      <UnderReview totals={sum} />
      {open ? (
        <View style={{ marginTop: 8 }}>
          <T sub size={13}>Dates</T>
          <Chips>
            <Chip label="This month" selected={range === 'month'} onPress={() => setRange('month')} />
            <Chip label="Last month" selected={range === 'last'} onPress={() => setRange('last')} />
            <Chip label="All" selected={range === 'all'} onPress={() => setRange('all')} />
            <Chip label="Custom" selected={range === 'custom'} onPress={() => setRange('custom')} />
          </Chips>
          {range === 'custom' ? (
            <Row style={{ gap: 8 }}>
              <View style={{ flex: 1 }}>
                <Field value={from} onChangeText={setFrom} placeholder="From YYYY-MM-DD" />
              </View>
              <View style={{ flex: 1 }}>
                <Field value={to} onChangeText={setTo} placeholder="To YYYY-MM-DD" />
              </View>
            </Row>
          ) : null}
          <T sub size={13}>Type</T>
          <Chips>
            {(['DEBIT', 'CREDIT', 'REFUND'] as TxType[]).map((t) => (
              <Chip key={t} label={t === 'DEBIT' ? 'Debit' : t === 'CREDIT' ? 'Credit' : 'Refund'} selected={type === t} onPress={() => setType(type === t ? null : t)} />
            ))}
          </Chips>
          <T sub size={13}>Need / want</T>
          <Chips>
            <Chip label="Need" selected={needWant === 'NEED'} onPress={() => setNeedWant(needWant === 'NEED' ? null : 'NEED')} />
            <Chip label="Want" selected={needWant === 'WANT'} onPress={() => setNeedWant(needWant === 'WANT' ? null : 'WANT')} />
            <Chip label="Pending only" selected={pendingOnly} onPress={() => setPendingOnly(!pendingOnly)} />
          </Chips>
          <T sub size={13}>Category / source</T>
          <Chips>
            {(cats ?? []).map((x) => (
              <Chip key={x.id} label={x.name} selected={categoryId === x.id} onPress={() => setCategoryId(categoryId === x.id ? null : x.id)} />
            ))}
          </Chips>
          <Btn
            title="Clear filters"
            small
            onPress={() => {
              setRange('month');
              setType(null);
              setCategoryId(null);
              setNeedWant(null);
              setPendingOnly(false);
            }}
          />
        </View>
      ) : null}
    </View>
  );

  return (
    <View style={{ flex: 1, backgroundColor: c.bg, paddingTop: insets.top }}>
      <TxList txs={data ?? []} header={header} empty="No payments match." />
    </View>
  );
}

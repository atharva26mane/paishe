import React from 'react';
import { SectionList, View } from 'react-native';

import type { ListTx } from '../lib/db';
import { dayLabel, ymd } from '../lib/dates';
import { formatMoney } from '../lib/money';
import { useTheme } from '../lib/theme';
import { sumTotals } from '../lib/totals';
import { AMOUNT_COL, TxItem } from './TxItem';
import { T } from './ui';

export function groupByDay(txs: ListTx[]) {
  const map = new Map<string, { title: string; data: ListTx[] }>();
  for (const t of txs) {
    const k = ymd(new Date(t.occurred_at));
    if (!map.has(k)) map.set(k, { title: dayLabel(t.occurred_at), data: [] });
    map.get(k)!.data.push(t);
  }
  return [...map.values()];
}

export function TxList({ txs, header, empty }: { txs: ListTx[]; header?: React.ReactElement; empty?: string }) {
  const { c } = useTheme();
  return (
    <SectionList
      style={{ flex: 1, backgroundColor: c.bg }}
      sections={groupByDay(txs)}
      keyExtractor={(t) => String(t.id)}
      renderItem={({ item }) => <TxItem tx={item} />}
      renderSectionHeader={({ section }) => (
        <View
          style={{
            flexDirection: 'row',
            backgroundColor: c.chip,
            marginHorizontal: 14,
            paddingHorizontal: 12,
            paddingVertical: 7,
            borderLeftWidth: 1,
            borderRightWidth: 1,
            borderColor: c.border,
          }}>
          <T bold size={12.5} style={{ flex: 1 }}>
            {section.title}
          </T>
          <T mono semi size={12.5}>
            {formatMoney(sumTotals(section.data).spent, false)}
          </T>
          <View style={{ width: AMOUNT_COL / 2 }} />
        </View>
      )}
      ListHeaderComponent={
        <>
          {header}
          {txs.length ? (
            <View
              style={{
                flexDirection: 'row',
                marginHorizontal: 14,
                marginTop: header ? 0 : 14,
                paddingHorizontal: 12,
                paddingVertical: 8,
                backgroundColor: c.card,
                borderWidth: 1,
                borderColor: c.border,
                borderBottomWidth: 2,
                borderBottomColor: c.text,
              }}>
              <T semi sub size={11.5} style={{ flex: 1 }}>
                Details
              </T>
              <T semi sub size={11.5}>Out</T>
              <T semi sub size={11.5} style={{ width: AMOUNT_COL / 2, textAlign: 'right' }}>
                In
              </T>
            </View>
          ) : null}
        </>
      }
      ListEmptyComponent={<T sub style={{ padding: 16 }}>{empty ?? 'Nothing here yet.'}</T>}
      stickySectionHeadersEnabled={false}
      contentContainerStyle={{ paddingBottom: 90 }}
    />
  );
}

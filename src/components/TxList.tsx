import React from 'react';
import { SectionList, View } from 'react-native';

import { Tx } from '../lib/db';
import { dayLabel, ymd } from '../lib/dates';
import { useTheme } from '../lib/theme';
import { TxItem } from './TxItem';
import { T } from './ui';

export function groupByDay(txs: Tx[]) {
  const map = new Map<string, { title: string; data: Tx[] }>();
  for (const t of txs) {
    const k = ymd(new Date(t.occurred_at));
    if (!map.has(k)) map.set(k, { title: dayLabel(t.occurred_at), data: [] });
    map.get(k)!.data.push(t);
  }
  return [...map.values()];
}

export function TxList({ txs, header, empty }: { txs: Tx[]; header?: React.ReactElement; empty?: string }) {
  const { c } = useTheme();
  return (
    <SectionList
      style={{ flex: 1, backgroundColor: c.bg }}
      sections={groupByDay(txs)}
      keyExtractor={(t) => String(t.id)}
      renderItem={({ item }) => <TxItem tx={item} />}
      renderSectionHeader={({ section }) => (
        <View style={{ backgroundColor: c.bg, paddingHorizontal: 12, paddingTop: 12, paddingBottom: 4 }}>
          <T bold sub size={13}>
            {section.title}
          </T>
        </View>
      )}
      ListHeaderComponent={header}
      ListEmptyComponent={<T sub style={{ padding: 16 }}>{empty ?? 'Nothing here yet.'}</T>}
      stickySectionHeadersEnabled={false}
      contentContainerStyle={{ paddingBottom: 90 }}
    />
  );
}

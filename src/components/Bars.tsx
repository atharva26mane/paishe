import React from 'react';
import { View } from 'react-native';

import { formatMoney } from '../lib/money';
import { useTheme } from '../lib/theme';
import { T } from './ui';

/** Simple horizontal bars, no chart library. */
export function Bars({ items, max }: { items: { label: string; value: number }[]; max: number }) {
  const { c } = useTheme();
  return (
    <View>
      {items.map((it, i) => (
        <View key={`${it.label}-${i}`} style={{ marginBottom: 8 }}>
          <View style={{ flexDirection: 'row', justifyContent: 'space-between' }}>
            <T size={14}>{it.label}</T>
            <T size={14} bold>
              {formatMoney(it.value)}
            </T>
          </View>
          <View style={{ height: 8, backgroundColor: c.chip, borderRadius: 4, marginTop: 3 }}>
            <View
              style={{
                height: 8,
                width: `${Math.max(2, Math.round((it.value / Math.max(1, max)) * 100))}%`,
                backgroundColor: c.accent,
                borderRadius: 4,
              }}
            />
          </View>
        </View>
      ))}
    </View>
  );
}

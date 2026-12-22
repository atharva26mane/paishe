import { router } from 'expo-router';
import React from 'react';
import { Pressable, View } from 'react-native';

import { Tx } from '../lib/db';
import { time12 } from '../lib/dates';
import { formatMoney } from '../lib/money';
import { typeColor, useTheme } from '../lib/theme';
import { T } from './ui';

export function TxItem({ tx }: { tx: Tx }) {
  const { c } = useTheme();
  const sign = tx.type === 'DEBIT' ? '−' : '+';
  const missing: string[] = [];
  if (tx.status === 'PENDING') {
    if (!tx.category_name) missing.push(tx.type === 'DEBIT' ? 'category' : 'source');
    if (tx.type === 'DEBIT' && !tx.need_want && !tx.category_skip) missing.push('Need/Want');
  }
  const bits = [
    tx.category_name ?? (tx.type === 'DEBIT' ? 'No category' : 'No source'),
    tx.need_want === 'NEED' ? 'Need' : tx.need_want === 'WANT' ? 'Want' : null,
    time12(tx.occurred_at),
  ]
    .filter(Boolean)
    .join(' · ');
  return (
    <Pressable
      onPress={() => router.push(`/tx/${tx.id}`)}
      style={({ pressed }) => ({
        flexDirection: 'row',
        alignItems: 'center',
        paddingVertical: 10,
        paddingHorizontal: 12,
        backgroundColor: pressed ? c.chip : c.card,
        borderBottomWidth: 1,
        borderBottomColor: c.border,
      })}>
      <View style={{ flex: 1, marginRight: 8 }}>
        <T numberOfLines={1}>
          {tx.merchant ?? (tx.type === 'DEBIT' ? 'Payment' : tx.type === 'CREDIT' ? 'Money in' : 'Refund')}
        </T>
        <T sub size={13} numberOfLines={1}>
          {bits}
        </T>
        {missing.length ? (
          <T size={12} color={c.warnText} numberOfLines={1}>
            Tap to add: {missing.join(' + ')}
          </T>
        ) : null}
      </View>
      <View style={{ alignItems: 'flex-end' }}>
        <T bold color={typeColor(c, tx.type)}>
          {sign}
          {formatMoney(tx.amount_paise)}
        </T>
        {tx.status === 'PENDING' ? (
          <View style={{ backgroundColor: c.warnBg, borderRadius: 6, paddingHorizontal: 6, marginTop: 2 }}>
            <T size={11} bold color={c.warnText}>
              PENDING
            </T>
          </View>
        ) : tx.status === 'IMPORTED' ? (
          <T size={11} sub>
            Imported
          </T>
        ) : null}
      </View>
    </Pressable>
  );
}

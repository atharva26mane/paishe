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
  const bits = [tx.category_name ?? 'No category', tx.need_want === 'NEED' ? 'Need' : tx.need_want === 'WANT' ? 'Want' : null, time12(tx.occurred_at)]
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
        ) : null}
      </View>
    </Pressable>
  );
}

import { router } from 'expo-router';
import React from 'react';
import { Pressable, View } from 'react-native';

import type { ListTx } from '../lib/db';
import { time12 } from '../lib/dates';
import { formatMoney } from '../lib/money';
import { useTheme } from '../lib/theme';
import { T } from './ui';

export const AMOUNT_COL = 82;

/** One ledger line: details, then the amount under "Out" or "In". */
export function TxItem({ tx }: { tx: ListTx }) {
  const { c } = useTheme();
  const out = tx.type === 'DEBIT';
  const held = !!tx.held;
  const pending = tx.status === 'PENDING' && !held;
  const missing: string[] = [];
  if (pending) {
    if (!tx.category_name) missing.push(out ? 'category' : 'source');
    if (out && !tx.need_want && !tx.category_skip) missing.push('Need/Want');
  }
  const bits = [
    tx.category_name ?? (out ? 'No category' : 'No source'),
    tx.need_want === 'NEED' ? 'Need' : tx.need_want === 'WANT' ? 'Want' : null,
    time12(tx.occurred_at),
    tx.status === 'IMPORTED' ? 'Imported' : null,
  ]
    .filter(Boolean)
    .join(' · ');
  const amount = formatMoney(tx.amount_paise, false);
  return (
    <Pressable
      onPress={() => router.push(`/tx/${tx.id}`)}
      style={({ pressed }) => ({
        flexDirection: 'row',
        alignItems: 'center',
        minHeight: 52,
        paddingVertical: 7,
        paddingHorizontal: 12,
        marginHorizontal: 14,
        backgroundColor: pending || held ? c.warnBg : pressed ? c.chip : c.card,
        borderBottomWidth: 1,
        borderLeftWidth: 1,
        borderRightWidth: 1,
        borderColor: c.border,
      })}>
      <View style={{ flex: 1, marginRight: 6 }}>
        <T semi size={14} numberOfLines={1}>
          {tx.merchant ?? (out ? 'Payment' : tx.type === 'CREDIT' ? 'Money in' : 'Refund')}
        </T>
        <T sub size={12} numberOfLines={1}>
          {bits}
        </T>
        {held ? (
          <T semi size={12} color={c.warnText} numberOfLines={2}>
            Under review, not counted yet
          </T>
        ) : null}
        {pending ? (
          <T semi size={12} color={c.warnText} numberOfLines={2}>
            {missing.length ? `Tap to add: ${missing.join(' + ')}` : 'Pending'}
          </T>
        ) : null}
      </View>
      <T mono size={13.5} color={c.debit} numberOfLines={1} style={{ minWidth: out ? AMOUNT_COL : AMOUNT_COL / 2, textAlign: 'right' }}>
        {out ? amount : ''}
      </T>
      <T mono size={13.5} color={tx.type === 'REFUND' ? c.refund : c.credit} numberOfLines={1} style={{ minWidth: out ? AMOUNT_COL / 2 : AMOUNT_COL, textAlign: 'right' }}>
        {out ? '' : amount}
      </T>
    </Pressable>
  );
}

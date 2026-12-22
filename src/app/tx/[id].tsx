import { router, useLocalSearchParams } from 'expo-router';
import React from 'react';
import { Alert } from 'react-native';

import { Btn, Card, Screen, Section, T } from '../../components/ui';
import { getTx } from '../../lib/db';
import { dayLabel, time12 } from '../../lib/dates';
import { headline } from '../../lib/money';
import PaisheNative from '../../lib/native';
import { typeColor, useTheme } from '../../lib/theme';
import { useData } from '../../lib/useData';

export default function TxDetail() {
  const { id } = useLocalSearchParams<{ id: string }>();
  const txId = Number(id);
  const { c } = useTheme();
  const { data: tx } = useData(() => getTx(txId), [txId]);

  if (tx === undefined) return <Screen><T>Loading…</T></Screen>;
  if (tx === null) return <Screen><T>This payment was deleted.</T></Screen>;

  return (
    <Screen>
      <Card>
        <T bold size={18} color={typeColor(c, tx.type)}>{headline(tx.type, tx.amount_paise, tx.merchant)}</T>
        <T sub size={13} style={{ marginTop: 4 }}>
          {[dayLabel(tx.occurred_at), time12(tx.occurred_at), tx.account_last4 ? `A/c ${tx.account_last4}` : null, tx.source]
            .filter(Boolean)
            .join(' · ')}
        </T>
        <T style={{ marginTop: 8 }}>Category: {tx.category_name ?? '—'}</T>
        {tx.type === 'DEBIT' ? <T>Need / Want: {tx.need_want === 'NEED' ? 'Need' : tx.need_want === 'WANT' ? 'Want' : '—'}</T> : null}
        <T>Note: {tx.note ?? '—'}</T>
        <T>Status: {tx.status === 'PENDING' ? 'Pending' : 'Done'}</T>
        {tx.upi_ref ? <T sub size={13}>Ref: {tx.upi_ref}</T> : null}
      </Card>
      <Btn title="Answer in popup" primary onPress={() => PaisheNative.showPopup(tx.id)} style={{ marginBottom: 8 }} />
      <Btn
        title="Delete payment"
        danger
        onPress={() =>
          Alert.alert('Delete this payment?', 'This cannot be undone.', [
            { text: 'Cancel', style: 'cancel' },
            {
              text: 'Delete',
              style: 'destructive',
              onPress: async () => {
                await PaisheNative.deleteTx(tx.id);
                router.back();
              },
            },
          ])
        }
      />
      {tx.raw_text ? (
        <>
          <Section title="Original message" />
          <Card>
            <T size={13} sub>{tx.raw_text}</T>
          </Card>
        </>
      ) : null}
    </Screen>
  );
}

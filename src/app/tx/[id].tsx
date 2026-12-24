import { router, Stack, useLocalSearchParams } from 'expo-router';
import React from 'react';
import { Alert, Pressable } from 'react-native';

import { answerJson, TxForm } from '../../components/TxForm';
import { Btn, Card, Screen, T } from '../../components/ui';
import { getTx } from '../../lib/db';
import { dayLabel, time12 } from '../../lib/dates';
import { headline } from '../../lib/money';
import PaisheNative from '../../lib/native';
import { typeColor, useTheme } from '../../lib/theme';
import { useData } from '../../lib/useData';

export default function TxEdit() {
  const { id } = useLocalSearchParams<{ id: string }>();
  const txId = Number(id);
  const { c } = useTheme();
  const { data: tx } = useData(() => getTx(txId), [txId]);

  if (tx === undefined) return <Screen><T>Loading…</T></Screen>;
  if (tx === null) return <Screen><T>This payment was deleted.</T></Screen>;

  const info = [
    dayLabel(tx.occurred_at),
    time12(tx.occurred_at),
    tx.account_last4 ? `A/c ${tx.account_last4}` : null,
    tx.source === 'NOTIFICATION' ? 'UPI app' : tx.source === 'MANUAL' ? 'Cash/manual' : tx.source === 'STATEMENT' ? `${tx.sender ?? ''} statement`.trim() : 'SMS',
    tx.bank && tx.source !== 'MANUAL' ? tx.bank : null,
    tx.status === 'PENDING' ? 'Pending' : tx.status === 'IMPORTED' ? 'Imported' : 'Done',
  ]
    .filter(Boolean)
    .join(' · ');

  const remove = () =>
    Alert.alert('Delete this payment?', 'It is removed for good, with any split linked to it.', [
      { text: 'Cancel', style: 'cancel' },
      {
        text: 'Delete',
        style: 'destructive',
        onPress: async () => {
          await PaisheNative.deleteTx(tx.id);
          router.back();
        },
      },
    ]);

  return (
    <Screen>
      <Stack.Screen
        options={{
          headerRight: () => (
            <Pressable accessibilityRole="button" accessibilityLabel="Delete payment" onPress={remove} style={({ pressed }) => ({ opacity: pressed ? 0.6 : 1, minHeight: 44, justifyContent: 'center', paddingHorizontal: 8 })}>
              <T bold size={14} color={c.danger}>Delete</T>
            </Pressable>
          ),
        }}
      />
      <T bold size={18} color={typeColor(c, tx.type)}>{headline(tx.type, tx.amount_paise, tx.merchant)}</T>
      <T sub size={12.5} style={{ marginTop: 2, marginBottom: 10 }}>{info}</T>

      <TxForm
        key={`${tx.id}-${tx.status}`}
        initial={tx}
        submitLabel="Save changes"
        requireComplete
        onSubmit={async (v) => {
          await PaisheNative.saveAnswer(tx.id, answerJson(v, { updateDetails: true }));
          router.back();
        }}
        details={
          tx.raw_text || tx.upi_ref || tx.out_of_totals || (tx.merchant_raw && tx.merchant_raw !== tx.merchant) ? (
            <Card>
              <T semi sub size={12} style={{ marginBottom: 4 }}>
                {tx.source === 'STATEMENT' ? 'Lines in the statement' : 'Original message'}
              </T>
              {tx.raw_text ? <T mono size={12}>{tx.raw_text}</T> : null}
              {tx.upi_ref ? <T mono sub size={12}>Ref {tx.upi_ref}</T> : null}
              {tx.out_of_totals ? <T sub size={12}>Left out of totals: failed and reversed</T> : null}
              {tx.merchant_raw && tx.merchant_raw !== tx.merchant ? <T sub size={12}>Name in the {tx.source === 'STATEMENT' ? 'statement' : 'SMS'}: {tx.merchant_raw}</T> : null}
            </Card>
          ) : null
        }
      />

      <Btn title="Answer in popup instead" onPress={() => PaisheNative.showPopup(tx.id)} style={{ marginTop: 10 }} />
    </Screen>
  );
}

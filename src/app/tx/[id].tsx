import { router, Stack, useLocalSearchParams } from 'expo-router';
import React from 'react';
import { Alert, Pressable } from 'react-native';

import { PaymentAlerts } from '../../components/Alerts';
import { answerJson, TxForm } from '../../components/TxForm';
import { Banner, Btn, Card, Screen, T } from '../../components/ui';
import { alertsOf } from '../../lib/alerts';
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
  const { data, error, reload } = useData(async () => {
    const tx = await getTx(txId);
    return { tx, alerts: tx ? await alertsOf([tx.id]) : [] };
  }, [txId]);

  if (!data) return <Screen><T>{error ? `Could not open this payment. ${error}` : 'Loading…'}</T></Screen>;
  const { tx, alerts } = data;
  if (!tx) return <Screen><T>This payment was deleted.</T></Screen>;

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
    Alert.alert('Delete this payment?', 'It leaves all lists and totals, with any split linked to it. The same alert can not bring it back.', [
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
      {tx.held ? <Banner text="Under review, so it is not counted yet. Tap to answer." onPress={() => router.push('/review')} /> : null}

      <TxForm
        key={txId}
        initial={tx}
        submitLabel="Save changes"
        requireComplete
        onSubmit={async (v) => {
          await PaisheNative.saveAnswer(tx.id, answerJson(v, { updateDetails: true }));
          router.back();
        }}
        details={
          <>
            {tx.out_of_totals || tx.category_skip ? (
              <Card>
                <T sub size={12}>Left out of totals: {tx.out_of_totals ? 'failed and reversed' : 'your own transfer or card bill'}</T>
              </Card>
            ) : null}
            <PaymentAlerts alerts={alerts.filter((a) => a.source !== 'MANUAL')} onChanged={reload} />
          </>
        }
      />

      <Btn title="Answer in popup instead" onPress={() => PaisheNative.showPopup(tx.id)} style={{ marginTop: 10 }} />
    </Screen>
  );
}

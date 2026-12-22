import { router, useLocalSearchParams } from 'expo-router';
import React from 'react';
import { Alert } from 'react-native';

import { answerJson, TxForm } from '../../components/TxForm';
import { Btn, Card, Screen, Section, T } from '../../components/ui';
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

  return (
    <Screen>
      <Card>
        <T bold size={18} color={typeColor(c, tx.type)}>{headline(tx.type, tx.amount_paise, tx.merchant)}</T>
        <T sub size={13} style={{ marginTop: 4 }}>
          {[dayLabel(tx.occurred_at), time12(tx.occurred_at), tx.account_last4 ? `A/c ${tx.account_last4}` : null,
            tx.source === 'NOTIFICATION' ? 'UPI app' : tx.source === 'MANUAL' ? 'Cash/manual' : tx.source === 'STATEMENT' ? `${tx.sender ?? ''} statement`.trim() : 'SMS',
            tx.bank && tx.source !== 'MANUAL' ? tx.bank : null,
            tx.status === 'PENDING' ? 'Pending' : tx.status === 'IMPORTED' ? 'Imported' : 'Done']
            .filter(Boolean)
            .join(' · ')}
        </T>
        {tx.upi_ref ? <T sub size={12}>Ref {tx.upi_ref}</T> : null}
        {tx.out_of_totals ? <T sub size={12}>Left out of totals: failed and reversed</T> : null}
        {tx.merchant_raw && tx.merchant_raw !== tx.merchant ? <T sub size={12}>Name in the {tx.source === 'STATEMENT' ? 'statement' : 'SMS'}: {tx.merchant_raw}</T> : null}
      </Card>
      {tx.raw_text && tx.status === 'IMPORTED' ? (
        <>
          <Section title={tx.source === 'STATEMENT' ? 'Lines in the statement' : 'Original message'} />
          <Card>
            <T size={13} sub>{tx.raw_text}</T>
          </Card>
        </>
      ) : null}

      <TxForm
        key={`${tx.id}-${tx.status}`}
        initial={tx}
        submitLabel="Save changes"
        requireComplete
        onSubmit={async (v) => {
          await PaisheNative.saveAnswer(tx.id, answerJson(v, { updateDetails: true }));
          router.back();
        }}
      />

      <Btn title="Answer in popup instead" onPress={() => PaisheNative.showPopup(tx.id)} style={{ marginTop: 12 }} />
      <Btn
        title="Delete payment"
        danger
        style={{ marginTop: 8 }}
        onPress={() =>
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
          ])
        }
      />
      {tx.raw_text && tx.status !== 'IMPORTED' ? (
        <>
          <Section title={tx.source === 'STATEMENT' ? 'Lines in the statement' : 'Original message'} />
          <Card>
            <T size={13} sub>{tx.raw_text}</T>
          </Card>
        </>
      ) : null}
    </Screen>
  );
}

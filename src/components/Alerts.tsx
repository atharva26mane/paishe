import React from 'react';
import { Alert, View } from 'react-native';

import { AlertRow, decisionLabel, reasonLabel, sourceLabel } from '../lib/alerts';
import { dayLabel, time12 } from '../lib/dates';
import { formatMoney } from '../lib/money';
import PaisheNative from '../lib/native';
import { useTheme } from '../lib/theme';
import { Btn, Card, T } from './ui';

/** What Paishe read in one alert. A part that was not in the message stays blank ("no name"). */
export function readLine(a: AlertRow): string {
  if (a.amount_paise == null || !a.type) return 'nothing it was sure of';
  const kind = a.type === 'DEBIT' ? 'money out' : a.type === 'CREDIT' ? 'money in' : 'refund';
  return [formatMoney(a.amount_paise), kind, a.name ?? 'no name', a.account_last4 ? `A/c ${a.account_last4}` : null, a.upi_ref ? `Ref ${a.upi_ref}` : null]
    .filter(Boolean)
    .join(' · ');
}

/** "These are two payments": takes an alert out of the payment it was joined to. Remembered, so it isn't asked again. */
export function askSeparate(evidenceId: number, onDone: () => void) {
  Alert.alert('Are these two payments?', 'This alert gets a payment of its own again, and both are counted. Paishe will not ask about these two again.', [
    { text: 'Cancel', style: 'cancel' },
    {
      text: 'Yes, two payments',
      onPress: async () => {
        try {
          const id = await PaisheNative.separate(evidenceId);
          if (id == null) Alert.alert('Nothing to take apart', 'This is the only alert of this payment.');
        } catch (e) {
          Alert.alert('That did not work, nothing was changed', String(e instanceof Error ? e.message : e));
        }
        onDone();
      },
    },
  ]);
}

/** The original alerts behind one payment. They are always kept as they came. */
export function PaymentAlerts({ alerts, onChanged }: { alerts: AlertRow[]; onChanged: () => void }) {
  const { c } = useTheme();
  if (!alerts.length) return null;
  return (
    <Card>
      <T semi sub size={12}>{alerts.length === 1 ? 'Original alert' : `${alerts.length} alerts for this one payment`}</T>
      {alerts.map((a, i) => (
        <View key={a.id} style={{ marginTop: 8, paddingTop: i ? 8 : 0, borderTopWidth: i ? 1 : 0, borderTopColor: c.border }}>
          <T semi size={13}>{sourceLabel(a)}</T>
          <T sub size={12}>{dayLabel(a.received_at)}, {time12(a.received_at)}</T>
          <T size={12.5}>Read: {readLine(a)}</T>
          {a.raw_text ? <T mono size={12} style={{ marginTop: 2 }}>{a.raw_text}</T> : null}
          <T sub size={12} style={{ marginTop: 2 }}>
            {[decisionLabel(a), reasonLabel(a.reason)].filter(Boolean).join(': ')}
          </T>
          {i > 0 ? <Btn title="This is another payment" small style={{ marginTop: 6, alignSelf: 'flex-start' }} onPress={() => askSeparate(a.id, onChanged)} /> : null}
        </View>
      ))}
    </Card>
  );
}

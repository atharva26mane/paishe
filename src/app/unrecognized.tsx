import React, { useState } from 'react';
import { Alert } from 'react-native';

import { Btn, Card, Chip, Chips, Field, Row, Screen, T } from '../components/ui';
import { q, run, TxType, Unrecognized } from '../lib/db';
import { dayLabel, time12 } from '../lib/dates';
import { guessAmount } from '../lib/guess';
import { parseAmountInput } from '../lib/money';
import PaisheNative from '../lib/native';
import { useTheme } from '../lib/theme';
import { useData } from '../lib/useData';

function Item({ u }: { u: Unrecognized }) {
  const { c } = useTheme();
  const [open, setOpen] = useState(false);
  const [type, setType] = useState<TxType>(/credit|receiv/i.test(u.raw_text) ? 'CREDIT' : 'DEBIT');
  const [amount, setAmount] = useState(guessAmount(u.raw_text));
  const [who, setWho] = useState('');
  const [err, setErr] = useState('');

  async function convert() {
    const p = parseAmountInput(amount);
    if (!p) return setErr('Enter a valid amount');
    await PaisheNative.convertUnrecognized(u.id, type, p, who.trim() || null);
  }

  return (
    <Card>
      <T sub size={12}>
        {dayLabel(u.received_at)} · {time12(u.received_at)} · {u.source === 'NOTIFICATION' ? 'App alert' : 'SMS'} · {u.sender ?? ''}
      </T>
      <T size={14} style={{ marginTop: 4 }}>{u.raw_text}</T>
      {!open ? (
        <Row style={{ marginTop: 8, gap: 8 }}>
          <Btn title="Turn into payment" small primary onPress={() => setOpen(true)} />
          <Btn
            title="Dismiss"
            small
            onPress={() =>
              Alert.alert('Dismiss this message?', undefined, [
                { text: 'Cancel', style: 'cancel' },
                { text: 'Dismiss', onPress: () => run("UPDATE unrecognized SET status='DISMISSED' WHERE id=?", [u.id]) },
              ])
            }
          />
        </Row>
      ) : (
        <>
          <Chips>
            {(['DEBIT', 'CREDIT', 'REFUND'] as TxType[]).map((t) => (
              <Chip key={t} label={t === 'DEBIT' ? 'Debit' : t === 'CREDIT' ? 'Credit' : 'Refund'} selected={type === t} onPress={() => setType(t)} />
            ))}
          </Chips>
          <Field label="Amount ₹" value={amount} onChangeText={setAmount} keyboardType="decimal-pad" />
          <Field label="Paid to / received from (optional)" value={who} onChangeText={setWho} />
          {err ? <T color={c.danger}>{err}</T> : null}
          <Row style={{ gap: 8 }}>
            <Btn title="Save + answer popup" small primary onPress={convert} />
            <Btn title="Cancel" small onPress={() => setOpen(false)} />
          </Row>
        </>
      )}
    </Card>
  );
}

export default function UnrecognizedScreen() {
  const { data } = useData(() => q<Unrecognized>("SELECT * FROM unrecognized WHERE status='OPEN' ORDER BY received_at DESC LIMIT 200"));
  return (
    <Screen>
      <T sub size={14} style={{ marginBottom: 8 }}>
        Money messages Paishe wasn&apos;t sure about. Turn one into a payment, or dismiss it.
      </T>
      {(data ?? []).length === 0 ? <T sub>Nothing here.</T> : null}
      {(data ?? []).map((u) => (
        <Item key={u.id} u={u} />
      ))}
    </Screen>
  );
}

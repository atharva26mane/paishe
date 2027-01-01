import React, { useState } from 'react';
import { Alert, View } from 'react-native';

import { Btn, Card, Chip, Chips, Field, Row, Screen, Section, T } from '../components/ui';
import { dues, OWED_COUNTS, OwedRow, q, run } from '../lib/db';
import { shortDate } from '../lib/dates';
import { formatMoney, parseAmountInput } from '../lib/money';
import PaisheNative from '../lib/native';
import { useTheme } from '../lib/theme';
import { useData } from '../lib/useData';

type Dir = 'THEY_OWE' | 'I_OWE';

function Friend({ dir, friend, due, rows }: { dir: Dir; friend: string; due: number; rows: OwedRow[] }) {
  const { c } = useTheme();
  const [open, setOpen] = useState(false);
  const [part, setPart] = useState('');

  async function settle(amount: number) {
    await PaisheNative.settle(dir, friend, amount);
    setPart('');
  }

  return (
    <Card>
      <Row>
        <View style={{ flex: 1 }}>
          <T bold>{friend}</T>
          <T sub size={13}>{dir === 'THEY_OWE' ? 'owes you' : 'you owe'}</T>
        </View>
        <T bold size={17} color={dir === 'THEY_OWE' ? c.credit : c.debit}>{formatMoney(due)}</T>
      </Row>
      <Row style={{ gap: 8, marginTop: 8, flexWrap: 'wrap' }}>
        <Btn
          title="Mark all settled"
          small
          primary
          onPress={() =>
            Alert.alert(`Settle ${formatMoney(due)} with ${friend}?`, undefined, [
              { text: 'Cancel', style: 'cancel' },
              { text: 'Settle', onPress: () => settle(due) },
            ])
          }
        />
        <Btn title={open ? 'Hide' : 'Details / part'} small onPress={() => setOpen(!open)} />
      </Row>
      {open ? (
        <>
          <Row style={{ gap: 8, marginTop: 8 }}>
            <View style={{ flex: 1 }}>
              <Field value={part} onChangeText={setPart} placeholder="Part amount ₹" keyboardType="decimal-pad" />
            </View>
            <Btn
              title="Settle part"
              small
              style={{ marginBottom: 8 }}
              onPress={() => {
                const a = parseAmountInput(part);
                if (a) settle(Math.min(a, due));
              }}
            />
          </Row>
          {rows.map((r) => (
            <T key={r.id} sub size={13}>
              {shortDate(r.created_at)} · {formatMoney(r.amount_paise)}
              {r.paid_paise ? ` (paid ${formatMoney(r.paid_paise)})` : ''}
              {r.note ? ` · ${r.note}` : ''}
            </T>
          ))}
        </>
      ) : null}
    </Card>
  );
}

export default function Owed() {
  const { c } = useTheme();
  const { data, reload } = useData(async () => {
    const [they, me, rows] = await Promise.all([
      dues('THEY_OWE'),
      dues('I_OWE'),
      q<OwedRow>(`SELECT * FROM owed WHERE ${OWED_COUNTS} ORDER BY created_at`),
    ]);
    return { they, me, rows };
  });
  const [dir, setDir] = useState<Dir>('THEY_OWE');
  const [friend, setFriend] = useState('');
  const [amount, setAmount] = useState('');
  const [note, setNote] = useState('');
  const [err, setErr] = useState('');

  async function add() {
    const a = parseAmountInput(amount);
    if (!friend.trim()) return setErr('Type a name');
    if (!a) return setErr('Enter a valid amount');
    await run('INSERT INTO owed(direction,friend,amount_paise,paid_paise,note,created_at) VALUES(?,?,?,0,?,?)', [
      dir,
      friend.trim(),
      a,
      note.trim() || null,
      Date.now(),
    ]);
    setFriend('');
    setAmount('');
    setNote('');
    setErr('');
    reload();
  }

  const rowsFor = (d: Dir, f: string) => (data?.rows ?? []).filter((r) => r.direction === d && r.friend.toLowerCase() === f.toLowerCase());

  return (
    <Screen>
      <Section title="Friends owe you" />
      {(data?.they ?? []).length === 0 ? <T sub>Nobody owes you.</T> : null}
      {(data?.they ?? []).map((d) => (
        <Friend key={`t-${d.friend}`} dir="THEY_OWE" friend={d.friend} due={d.due} rows={rowsFor('THEY_OWE', d.friend)} />
      ))}
      <Section title="You owe" />
      {(data?.me ?? []).length === 0 ? <T sub>You owe nobody.</T> : null}
      {(data?.me ?? []).map((d) => (
        <Friend key={`m-${d.friend}`} dir="I_OWE" friend={d.friend} due={d.due} rows={rowsFor('I_OWE', d.friend)} />
      ))}

      <Section title="Add by hand" />
      <Card>
        <Chips>
          <Chip label="They owe me" selected={dir === 'THEY_OWE'} onPress={() => setDir('THEY_OWE')} />
          <Chip label="I owe them" selected={dir === 'I_OWE'} onPress={() => setDir('I_OWE')} />
        </Chips>
        <Field label="Friend" value={friend} onChangeText={setFriend} />
        <Field label="Amount ₹" value={amount} onChangeText={setAmount} keyboardType="decimal-pad" />
        <Field label="Note" value={note} onChangeText={setNote} placeholder="Optional" />
        {err ? <T color={c.danger}>{err}</T> : null}
        <Btn title="Add" primary onPress={add} />
      </Card>
      <T sub size={12}>
        Splits in the popup add &quot;they owe me&quot; automatically. &quot;Friend paid back&quot; (money in) and
        &quot;Sent to friend&quot; (money out) settle them.
      </T>
    </Screen>
  );
}

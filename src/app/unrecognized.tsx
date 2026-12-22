import React, { useMemo, useState } from 'react';
import { Alert } from 'react-native';

import { Btn, Card, Chip, Chips, Field, Row, Screen, T } from '../components/ui';
import { q, run, TxType, Unrecognized } from '../lib/db';
import { dayLabel, time12 } from '../lib/dates';
import { guessAmountIndex, numbersIn } from '../lib/formats';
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
            <Btn title={u.import_id ? 'Save' : 'Save + answer popup'} small primary onPress={convert} />
            <Btn title="Cancel" small onPress={() => setOpen(false)} />
          </Row>
        </>
      )}
    </Card>
  );
}

type Group = { key: string; bank: string | null; items: Unrecognized[] };

const TYPE_LABEL: Record<TxType, string> = { DEBIT: 'Spent', CREDIT: 'Earned', REFUND: 'Refund' };

/** One message format, many messages: pick the amount and the type once, and it is used for all of them. */
function GroupCard({ g }: { g: Group }) {
  const { c } = useTheme();
  const sample = g.items[0];
  const nums = useMemo(() => numbersIn(sample.raw_text), [sample.raw_text]);
  const [open, setOpen] = useState(false);
  const [showAll, setShowAll] = useState(false);
  const [idx, setIdx] = useState(() => guessAmountIndex(sample.raw_text));
  const [type, setType] = useState<TxType>(/credit|receiv/i.test(sample.raw_text) ? 'CREDIT' : 'DEBIT');
  const [busy, setBusy] = useState(false);

  async function fix(action: 'TX' | 'IGNORE') {
    setBusy(true);
    try {
      const n = await PaisheNative.fixFormat(g.key, action, action === 'TX' ? type : null, action === 'TX' ? idx : null);
      Alert.alert(action === 'TX' ? `Saved ${n} payments` : `Dismissed ${n} messages`, 'Future messages like this are read the same way.');
    } finally {
      setBusy(false);
    }
  }

  if (g.items.length === 1) return <Item u={sample} />;

  return (
    <Card>
      <T bold>
        {g.items.length} messages like this{g.bank ? ` · ${g.bank}` : ''}
      </T>
      <T size={14} style={{ marginTop: 4 }}>{sample.raw_text}</T>
      {!open ? (
        <Row style={{ marginTop: 8, gap: 8, flexWrap: 'wrap' }}>
          <Btn title={`Fix all ${g.items.length}`} small primary onPress={() => setOpen(true)} />
          <Btn
            title="Not payments"
            small
            onPress={() =>
              Alert.alert(`Dismiss all ${g.items.length}?`, 'Future messages like this are ignored too.', [
                { text: 'Cancel', style: 'cancel' },
                { text: 'Dismiss all', onPress: () => fix('IGNORE') },
              ])
            }
          />
          <Btn title={showAll ? 'Hide each' : 'Show each'} small onPress={() => setShowAll(!showAll)} />
        </Row>
      ) : (
        <>
          <T sub size={13} style={{ marginTop: 8 }}>Which number is the amount?</T>
          <Chips>
            {nums.map((n, i) => (
              <Chip key={`${i}-${n}`} label={n} selected={idx === i} onPress={() => setIdx(i)} />
            ))}
          </Chips>
          <T sub size={13}>Money went</T>
          <Chips>
            {(['DEBIT', 'CREDIT', 'REFUND'] as TxType[]).map((t) => (
              <Chip key={t} label={TYPE_LABEL[t]} selected={type === t} onPress={() => setType(t)} />
            ))}
          </Chips>
          <T sub size={12} style={{ marginBottom: 6 }}>
            Old (scanned) messages are saved as Imported. New ones go to Pending.
          </T>
          <Row style={{ gap: 8 }}>
            <Btn title={busy ? 'Saving…' : `Save all ${g.items.length}`} small primary disabled={busy || !nums.length} onPress={() => fix('TX')} />
            <Btn title="Cancel" small onPress={() => setOpen(false)} />
          </Row>
          {!nums.length ? <T color={c.danger} size={13}>No numbers in this message.</T> : null}
        </>
      )}
      {showAll ? g.items.map((u) => <Item key={u.id} u={u} />) : null}
    </Card>
  );
}

export default function UnrecognizedScreen() {
  const { data } = useData(async () => {
    const rows = await q<Unrecognized>("SELECT * FROM unrecognized WHERE status='OPEN' ORDER BY received_at DESC LIMIT 3000");
    const map = new Map<string, Group>();
    for (const u of rows) {
      const k = u.format_key ?? `one:${u.id}`;
      if (!map.has(k)) map.set(k, { key: k, bank: u.bank, items: [] });
      map.get(k)!.items.push(u);
    }
    return [...map.values()].sort((a, b) => b.items.length - a.items.length);
  });
  return (
    <Screen>
      <T sub size={14} style={{ marginBottom: 8 }}>
        Money messages Paishe wasn&apos;t sure about, grouped by format. One fix covers every message of that format.
      </T>
      {(data ?? []).length === 0 ? <T sub>Nothing here.</T> : null}
      {(data ?? []).map((g) => (
        <GroupCard key={g.key} g={g} />
      ))}
    </Screen>
  );
}

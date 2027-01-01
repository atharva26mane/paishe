import React, { useMemo, useState } from 'react';
import { Alert } from 'react-native';

import { q, run, TxType, Unrecognized } from '../lib/db';
import { dayLabel, time12 } from '../lib/dates';
import { guessAmountIndex, numbersIn } from '../lib/formats';
import { guessAmount } from '../lib/guess';
import { parseAmountInput } from '../lib/money';
import PaisheNative from '../lib/native';
import { useTheme } from '../lib/theme';
import { Btn, Card, Chip, Chips, Field, Row, T } from './ui';

/** Messages about money that Paishe could not read for sure. Nothing is filled in for him: he picks. */

const TYPES: { type: TxType; label: string }[] = [
  { type: 'DEBIT', label: 'Money out' },
  { type: 'CREDIT', label: 'Money in' },
  { type: 'REFUND', label: 'Refund' },
];

function TypeChips({ value, onPick }: { value: TxType | null; onPick: (t: TxType) => void }) {
  return (
    <Chips>
      {TYPES.map((x) => (
        <Chip key={x.type} label={x.label} selected={value === x.type} onPress={() => onPick(x.type)} />
      ))}
    </Chips>
  );
}

function Item({ u }: { u: Unrecognized }) {
  const { c } = useTheme();
  const likely = useMemo(() => guessAmount(u.raw_text), [u.raw_text]);
  const [open, setOpen] = useState(false);
  const [type, setType] = useState<TxType | null>(null);
  const [amount, setAmount] = useState('');
  const [who, setWho] = useState('');
  const [err, setErr] = useState('');
  const [busy, setBusy] = useState(false);

  async function convert() {
    const p = parseAmountInput(amount);
    if (!p) return setErr('Enter a valid amount');
    if (!type) return setErr('Pick money out, money in or refund');
    setErr('');
    setBusy(true);
    try {
      await PaisheNative.convertUnrecognized(u.id, type, p, who.trim() || null);
    } catch (e) {
      setErr(String(e instanceof Error ? e.message : e));
    } finally {
      setBusy(false);
    }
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
          <T sub size={13} style={{ marginTop: 8, marginBottom: 4 }}>Was it</T>
          <TypeChips value={type} onPick={setType} />
          <Field label="Amount ₹" value={amount} onChangeText={setAmount} keyboardType="decimal-pad" />
          {likely && amount !== likely ? (
            <Chips>
              <Chip label={`Use ${likely}?`} onPress={() => setAmount(likely)} />
            </Chips>
          ) : null}
          <Field label="Paid to / received from (optional)" value={who} onChangeText={setWho} />
          {err ? <T color={c.danger}>{err}</T> : null}
          <Row style={{ gap: 8 }}>
            <Btn title={u.import_id ? 'Save' : 'Save + answer popup'} small primary disabled={busy} onPress={convert} />
            <Btn title="Cancel" small onPress={() => setOpen(false)} />
          </Row>
        </>
      )}
    </Card>
  );
}

export type Group = { key: string; bank: string | null; items: Unrecognized[] };

/** One message format, many messages: pick the amount and the type once, and it is used for all of them. */
function GroupCard({ g }: { g: Group }) {
  const { c } = useTheme();
  const sample = g.items[0];
  const nums = useMemo(() => numbersIn(sample.raw_text), [sample.raw_text]);
  const likely = useMemo(() => guessAmountIndex(sample.raw_text), [sample.raw_text]);
  const [open, setOpen] = useState(false);
  const [showAll, setShowAll] = useState(false);
  const [idx, setIdx] = useState<number | null>(null);
  const [type, setType] = useState<TxType | null>(null);
  const [busy, setBusy] = useState(false);

  async function fix(action: 'TX' | 'IGNORE') {
    setBusy(true);
    try {
      const n = await PaisheNative.fixFormat(g.key, action, action === 'TX' ? type : null, action === 'TX' ? idx : null);
      Alert.alert(action === 'TX' ? `Saved ${n} payments` : `Dismissed ${n} messages`, 'Future messages like this are read the same way.');
    } catch (e) {
      Alert.alert('That did not work, nothing was changed', String(e instanceof Error ? e.message : e));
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
              <Chip key={`${i}-${n}`} label={i === likely && nums.length > 1 ? `${n} (likely)` : n} selected={idx === i} onPress={() => setIdx(i)} />
            ))}
          </Chips>
          <T sub size={13}>Was it</T>
          <TypeChips value={type} onPick={setType} />
          <T sub size={12} style={{ marginBottom: 6 }}>
            Old (scanned) messages are saved as Imported. New ones go to Pending.
          </T>
          <Row style={{ gap: 8 }}>
            <Btn title={busy ? 'Saving…' : `Save all ${g.items.length}`} small primary disabled={busy || idx == null || !type} onPress={() => fix('TX')} />
            <Btn title="Cancel" small onPress={() => setOpen(false)} />
          </Row>
          {!nums.length ? <T color={c.danger} size={13}>No numbers in this message.</T> : null}
        </>
      )}
      {showAll ? g.items.map((u) => <Item key={u.id} u={u} />) : null}
    </Card>
  );
}

/** Every open message, grouped by format, biggest group first. */
export async function loadUnclear(): Promise<Group[]> {
  const rows = await q<Unrecognized>("SELECT * FROM unrecognized WHERE status='OPEN' ORDER BY received_at DESC, id DESC");
  const map = new Map<string, Group>();
  for (const u of rows) {
    const k = u.format_key ?? `one:${u.id}`;
    const g = map.get(k);
    if (g) g.items.push(u);
    else map.set(k, { key: k, bank: u.bank, items: [u] });
  }
  return [...map.values()].sort((a, b) => b.items.length - a.items.length);
}

/** Cards shown before "Show more". */
const PAGE = 50;

export function UnclearList({ groups }: { groups: Group[] }) {
  const [shown, setShown] = useState(PAGE);
  return (
    <>
      {groups.slice(0, shown).map((g) => (
        <GroupCard key={g.key} g={g} />
      ))}
      {groups.length > shown ? <Btn title={`Show more (${groups.length - shown} left)`} onPress={() => setShown(shown + PAGE)} /> : null}
    </>
  );
}

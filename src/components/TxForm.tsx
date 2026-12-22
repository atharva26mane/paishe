import React, { useEffect, useMemo, useState } from 'react';
import { View } from 'react-native';

import { Cat, categories, Due, dues, friendNames, splitsFor, Tx, TxType } from '../lib/db';
import { hm, parseYmd, ymd } from '../lib/dates';
import { formatMoney, parseAmountInput, plainAmount } from '../lib/money';
import { useTheme } from '../lib/theme';
import { Btn, Chip, Chips, Field, Row, Section, T } from './ui';

export type FormValue = {
  type: TxType;
  amountPaise: number;
  merchant: string | null;
  occurredAt: number;
  categoryId: number | null;
  needWant: 'NEED' | 'WANT' | null;
  note: string | null;
  splits: { friend: string; amountPaise: number }[];
  settleFriend: string | null;
};

type SplitRow = { name: string; amount: string; manual: boolean };

/** Same fields as the popup, plus merchant and date/time. Used for edit and for manual (cash) add. */
export function TxForm({
  initial,
  submitLabel,
  requireComplete,
  onSubmit,
}: {
  initial?: Tx | null;
  submitLabel: string;
  requireComplete: boolean;
  onSubmit: (v: FormValue) => Promise<void>;
}) {
  const { c } = useTheme();
  const [cats, setCats] = useState<Cat[]>([]);
  const [srcs, setSrcs] = useState<Cat[]>([]);
  const [theyOwe, setTheyOwe] = useState<Due[]>([]);
  const [iOwe, setIOwe] = useState<Due[]>([]);
  const [friends, setFriends] = useState<string[]>([]);

  const start = initial ? new Date(initial.occurred_at) : new Date();
  const [type, setType] = useState<TxType>(initial?.type ?? 'DEBIT');
  const [amount, setAmount] = useState(initial ? plainAmount(initial.amount_paise) : '');
  const [merchant, setMerchant] = useState(initial?.merchant ?? '');
  const [date, setDate] = useState(ymd(start));
  const [time, setTime] = useState(hm(start));
  const [categoryId, setCategoryId] = useState<number | null>(initial?.category_id ?? null);
  const [needWant, setNeedWant] = useState<'NEED' | 'WANT' | null>(initial?.need_want ?? null);
  const [note, setNote] = useState(initial?.note ?? '');
  const [splitOn, setSplitOn] = useState(false);
  const [splits, setSplits] = useState<SplitRow[]>([]);
  const [settleFriend, setSettleFriend] = useState<string | null>(null);
  const [err, setErr] = useState('');
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    Promise.all([categories('CATEGORY'), categories('SOURCE'), dues('THEY_OWE'), dues('I_OWE'), friendNames()]).then(
      ([a, b, d1, d2, f]) => {
        setCats(a);
        setSrcs(b);
        setTheyOwe(d1);
        setIOwe(d2);
        setFriends(f);
      },
    );
    if (initial) {
      splitsFor(initial.id).then((rows) => {
        if (rows.length) {
          setSplits(rows.map((r) => ({ name: r.friend, amount: plainAmount(r.amount_paise), manual: true })));
          setSplitOn(true);
        }
      });
    }
  }, [initial]);

  const labels = type === 'DEBIT' ? cats : srcs;
  const cat = labels.find((x) => x.id === categoryId) ?? null;
  const total = parseAmountInput(amount);

  const myShare = useMemo(() => {
    if (!total) return 0;
    return Math.max(0, total - splits.reduce((s, r) => s + (parseAmountInput(r.amount) ?? 0), 0));
  }, [total, splits]);

  function rebalance(rows: SplitRow[], t: number | null): SplitRow[] {
    if (!t) return rows;
    const manualSum = rows.filter((r) => r.manual).reduce((s, r) => s + (parseAmountInput(r.amount) ?? 0), 0);
    const auto = rows.filter((r) => !r.manual);
    if (!auto.length) return rows;
    const each = Math.floor(Math.max(0, t - manualSum) / (auto.length + 1));
    return rows.map((r) => (r.manual ? r : { ...r, amount: plainAmount(each) }));
  }

  function changeType(t: TxType) {
    if (t === type) return;
    if ((t === 'DEBIT') !== (type === 'DEBIT')) {
      setCategoryId(t === 'REFUND' ? (srcs.find((s) => s.role === 'REFUND')?.id ?? null) : null);
      setSettleFriend(null);
    }
    setType(t);
  }

  async function submit() {
    setErr('');
    if (!total) return setErr('Enter a valid amount');
    const day = parseYmd(date);
    const tm = /^(\d{1,2}):(\d{2})$/.exec(time.trim());
    if (day == null || !tm || Number(tm[1]) > 23 || Number(tm[2]) > 59) return setErr('Date must be YYYY-MM-DD and time HH:MM');
    const occurredAt = day + Number(tm[1]) * 3600000 + Number(tm[2]) * 60000;
    if (requireComplete) {
      if (!cat) return setErr(type === 'DEBIT' ? 'Pick a category' : 'Pick a source');
      if (type === 'DEBIT' && !cat.skip_totals && !needWant) return setErr('Pick Need or Want');
    }
    const splitList: { friend: string; amountPaise: number }[] = [];
    if (type === 'DEBIT' && splitOn) {
      for (const r of splits) {
        if (!r.name.trim() && !r.amount.trim()) continue;
        if (!r.name.trim()) return setErr("Type the friend's name");
        const a = parseAmountInput(r.amount);
        if (!a) return setErr(`Enter what ${r.name} owes you`);
        splitList.push({ friend: r.name.trim(), amountPaise: a });
      }
      if (splitList.reduce((s, r) => s + r.amountPaise, 0) > total) return setErr('Friends owe more than the payment');
    }
    setBusy(true);
    try {
      await onSubmit({
        type,
        amountPaise: total,
        merchant: merchant.trim() || null,
        occurredAt,
        categoryId: cat?.id ?? null,
        needWant: type === 'DEBIT' ? needWant : null,
        note: note.trim() || null,
        splits: splitList,
        settleFriend,
      });
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  }

  const used = new Set(splits.map((s) => s.name.toLowerCase()));

  return (
    <View>
      <Section title="Type" />
      <Chips>
        {(['DEBIT', 'CREDIT', 'REFUND'] as TxType[]).map((t) => (
          <Chip key={t} label={t === 'DEBIT' ? 'Debit' : t === 'CREDIT' ? 'Credit' : 'Refund'} selected={type === t} onPress={() => changeType(t)} />
        ))}
      </Chips>
      <Field
        label="Amount ₹"
        value={amount}
        keyboardType="decimal-pad"
        onChangeText={(v) => {
          setAmount(v);
          if (splitOn) setSplits((s) => rebalance(s, parseAmountInput(v)));
        }}
      />
      <Field label={type === 'DEBIT' ? 'Paid to' : 'Received from'} value={merchant} onChangeText={setMerchant} placeholder="Shop or person" />
      <Row style={{ gap: 8 }}>
        <View style={{ flex: 1 }}>
          <Field label="Date (YYYY-MM-DD)" value={date} onChangeText={setDate} />
        </View>
        <View style={{ flex: 1 }}>
          <Field label="Time (HH:MM, 24h)" value={time} onChangeText={setTime} />
        </View>
      </Row>

      <Section title={type === 'DEBIT' ? 'Category' : 'Source'} />
      <Chips>
        {labels.map((x) => (
          <Chip
            key={x.id}
            label={x.name}
            selected={x.id === categoryId}
            onPress={() => {
              setCategoryId(categoryId === x.id ? null : x.id);
              setSettleFriend(null);
            }}
          />
        ))}
      </Chips>

      {type === 'DEBIT' && !cat?.skip_totals ? (
        <>
          <Section title="Need or want?" />
          <Chips>
            <Chip label="Need" selected={needWant === 'NEED'} onPress={() => setNeedWant(needWant === 'NEED' ? null : 'NEED')} />
            <Chip label="Want" selected={needWant === 'WANT'} onPress={() => setNeedWant(needWant === 'WANT' ? null : 'WANT')} />
          </Chips>
        </>
      ) : null}

      {type === 'DEBIT' && cat?.role === 'SENT_TO_FRIEND' && iOwe.length ? (
        <>
          <Section title="Paying back a friend you owe?" />
          <Chips>
            {iOwe.map((d) => (
              <Chip
                key={d.friend}
                label={`${d.friend} (${formatMoney(d.due)})`}
                selected={settleFriend?.toLowerCase() === d.friend.toLowerCase()}
                onPress={() => setSettleFriend(settleFriend?.toLowerCase() === d.friend.toLowerCase() ? null : d.friend)}
              />
            ))}
          </Chips>
        </>
      ) : null}

      {type !== 'DEBIT' && cat?.role === 'FRIEND_PAID_BACK' ? (
        <>
          <Section title="Who paid you back?" />
          {theyOwe.length === 0 ? <T sub>Nobody owes you right now.</T> : null}
          <Chips>
            {theyOwe.map((d) => (
              <Chip
                key={d.friend}
                label={`${d.friend} (${formatMoney(d.due)})`}
                selected={settleFriend?.toLowerCase() === d.friend.toLowerCase()}
                onPress={() => setSettleFriend(settleFriend?.toLowerCase() === d.friend.toLowerCase() ? null : d.friend)}
              />
            ))}
          </Chips>
        </>
      ) : null}

      {type === 'DEBIT' ? (
        <>
          <Section title="Split" />
          <Chips>
            <Chip
              label={splitOn ? 'Split: ON' : 'Split with friends'}
              selected={splitOn}
              onPress={() => {
                const on = !splitOn;
                setSplitOn(on);
                if (on && !splits.length) setSplits(rebalance([{ name: '', amount: '', manual: false }], total));
              }}
            />
          </Chips>
          {splitOn ? (
            <>
              <T sub size={13}>Each friend owes you (your share: {formatMoney(myShare)})</T>
              {splits.map((r, i) => (
                <Row key={i} style={{ gap: 6 }}>
                  <View style={{ flex: 1.4 }}>
                    <Field
                      value={r.name}
                      placeholder="Friend name"
                      onChangeText={(v) => setSplits((s) => s.map((x, j) => (j === i ? { ...x, name: v } : x)))}
                    />
                  </View>
                  <View style={{ flex: 1 }}>
                    <Field
                      value={r.amount}
                      placeholder="₹"
                      keyboardType="decimal-pad"
                      onChangeText={(v) => setSplits((s) => s.map((x, j) => (j === i ? { ...x, amount: v, manual: true } : x)))}
                    />
                  </View>
                  <Btn
                    title="✕"
                    small
                    onPress={() => {
                      const next = rebalance(splits.filter((_, j) => j !== i), total);
                      setSplits(next);
                      if (!next.length) setSplitOn(false);
                    }}
                    style={{ marginBottom: 8 }}
                  />
                </Row>
              ))}
              <Chips>
                <Chip label="+ Add friend" onPress={() => setSplits((s) => rebalance([...s, { name: '', amount: '', manual: false }], total))} />
                {friends
                  .filter((f) => !used.has(f.toLowerCase()))
                  .slice(0, 8)
                  .map((f) => (
                    <Chip
                      key={f}
                      label={f}
                      onPress={() =>
                        setSplits((s) => {
                          const idx = s.findIndex((x) => !x.name.trim());
                          const next = idx >= 0 ? s.map((x, j) => (j === idx ? { ...x, name: f } : x)) : [...s, { name: f, amount: '', manual: false }];
                          return rebalance(next, total);
                        })
                      }
                    />
                  ))}
              </Chips>
            </>
          ) : null}
        </>
      ) : null}

      <Field label="Note" value={note} onChangeText={setNote} placeholder="Optional" />
      {err ? (
        <T bold color={c.danger} style={{ marginBottom: 8 }}>
          {err}
        </T>
      ) : null}
      <Btn title={submitLabel} primary onPress={submit} disabled={busy} />
    </View>
  );
}

export function answerJson(v: FormValue, extra: Record<string, unknown> = {}) {
  return JSON.stringify({
    type: v.type,
    amountPaise: v.amountPaise,
    categoryId: v.categoryId,
    needWant: v.needWant,
    note: v.note,
    splits: v.splits,
    settleFriend: v.settleFriend,
    merchant: v.merchant,
    occurredAt: v.occurredAt,
    ...extra,
  });
}

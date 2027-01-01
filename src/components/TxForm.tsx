import React, { useEffect, useMemo, useRef, useState } from 'react';
import { View } from 'react-native';

import { Cat, categories, Due, dues, friendNames, getTx, settledWith, splitsFor, Tx, TxType } from '../lib/db';
import { blankDraft, Draft, draftOf, rebase, sameDraft, whenPaid } from '../lib/form';
import { formatMoney, parseAmountInput, plainAmount } from '../lib/money';
import { Fonts, useTheme } from '../lib/theme';
import { FormRow, Ledger, NeedWantStamps, RowInput } from './ledger';
import { Btn, Chip, Chips, Field, Row, T } from './ui';

/** Categories shown before "N more". */
const SHORT = 7;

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

async function loadSplits(txId: number): Promise<SplitRow[]> {
  return (await splitsFor(txId)).map((r) => ({ name: r.friend, amount: plainAmount(r.amount_paise), manual: true }));
}

/** Same fields as the popup, plus merchant and date/time. Used for edit and for manual (cash) add. */
export function TxForm({
  initial,
  submitLabel,
  requireComplete,
  onSubmit,
  details,
}: {
  initial?: Tx | null;
  submitLabel: string;
  requireComplete: boolean;
  onSubmit: (v: FormValue) => Promise<void>;
  /** shown between the fields and the Save button (original message etc.) */
  details?: React.ReactNode;
}) {
  const { c } = useTheme();
  const [cats, setCats] = useState<Cat[]>([]);
  const [srcs, setSrcs] = useState<Cat[]>([]);
  const [theyOwe, setTheyOwe] = useState<Due[]>([]);
  const [iOwe, setIOwe] = useState<Due[]>([]);
  const [friends, setFriends] = useState<string[]>([]);

  // [base] is the payment as the boxes last followed it, to tell what he typed from what was there
  const [base, setBase] = useState<Draft>(() => (initial ? draftOf(initial) : blankDraft()));
  const [draft, setDraft] = useState<Draft>(base);
  const set = (part: Partial<Draft>) => setDraft((d) => ({ ...d, ...part }));
  const saved = initial ? draftOf(initial) : base;
  if (!sameDraft(saved, base)) {
    setBase(saved);
    setDraft(rebase(draft, base, saved));
  }
  const { type, amount, merchant, date, time, categoryId, needWant, note } = draft;
  const splitsTouched = useRef(false);
  const [settledBefore, setSettledBefore] = useState<string | null>(null);
  const [splitOn, setSplitOn] = useState(false);
  const [splits, setSplits] = useState<SplitRow[]>([]);
  const [settleFriend, setSettleFriend] = useState<string | null>(null);
  const [err, setErr] = useState('');
  const [busy, setBusy] = useState(false);
  const saving = useRef(false);
  const [allCats, setAllCats] = useState(false);
  const [typeOpen, setTypeOpen] = useState(false);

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
      settledWith(initial.id).then(setSettledBefore);
      loadSplits(initial.id).then((rows) => {
        // [initial] loads again whenever anything in Paishe changes: a split he is typing stays
        if (splitsTouched.current) return;
        setSplits(rows);
        setSplitOn(rows.length > 0);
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

  function editSplits(change: (rows: SplitRow[]) => SplitRow[]) {
    splitsTouched.current = true;
    setSplits(change);
  }

  function changeType(t: TxType) {
    if (t === type) return;
    if ((t === 'DEBIT') !== (type === 'DEBIT')) {
      set({ categoryId: t === 'REFUND' ? (srcs.find((s) => s.role === 'REFUND')?.id ?? null) : null });
      setSettleFriend(null);
    }
    set({ type: t });
  }

  async function submit() {
    if (saving.current) return; // a second tap while the first is being saved
    saving.current = true;
    setBusy(true);
    setErr('');
    try {
      const problem = await save();
      if (problem) setErr(problem);
    } catch (e) {
      setErr(String(e instanceof Error ? e.message : e));
    } finally {
      saving.current = false;
      setBusy(false);
    }
  }

  /** Returns what is missing, or null once saved. */
  async function save(): Promise<string | null> {
    let d = draft;
    let rows = splitOn ? splits : [];
    let original: number | null = null;
    if (initial) {
      // another alert may have filled something in a moment ago: what he didn't touch must not go back
      const now = await getTx(initial.id);
      if (!now) return 'This payment was deleted meanwhile.';
      d = rebase(draft, base, draftOf(now));
      original = now.occurred_at;
      if (!splitsTouched.current) rows = await loadSplits(now.id);
    }
    const debit = d.type === 'DEBIT';
    const paise = parseAmountInput(d.amount);
    if (!paise) return 'Enter a valid amount';
    const occurredAt = whenPaid(d.date, d.time, original);
    if (occurredAt == null) return 'Date must be YYYY-MM-DD and time HH:MM';
    const picked = (debit ? cats : srcs).find((x) => x.id === d.categoryId) ?? null;
    if (requireComplete) {
      if (!picked) return debit ? 'Pick a category' : 'Pick a source';
      if (debit && !picked.skip_totals && !d.needWant) return 'Pick Need or Want';
    }
    const splitList: { friend: string; amountPaise: number }[] = [];
    for (const r of debit ? rows : []) {
      if (!r.name.trim() && !r.amount.trim()) continue;
      if (!r.name.trim()) return "Type the friend's name";
      const a = parseAmountInput(r.amount);
      if (!a) return `Enter what ${r.name} owes you`;
      splitList.push({ friend: r.name.trim(), amountPaise: a });
    }
    if (splitList.reduce((s, r) => s + r.amountPaise, 0) > paise) return 'Friends owe more than the payment';
    await onSubmit({
      type: d.type,
      amountPaise: paise,
      merchant: d.merchant.trim() || null,
      occurredAt,
      categoryId: picked?.id ?? null,
      needWant: debit ? d.needWant : null,
      note: d.note.trim() || null,
      splits: splitList,
      settleFriend,
    });
    return null;
  }

  const used = new Set(splits.map((s) => s.name.toLowerCase()));

  const editing = !!initial;
  const typeName = type === 'DEBIT' ? 'Debit' : type === 'CREDIT' ? 'Credit' : 'Refund';
  const whoLabel = type === 'DEBIT' ? 'Paid to' : 'From';
  const shown = allCats ? labels : labels.filter((x, i) => i < SHORT || x.id === categoryId);
  const hidden = labels.length - shown.length;

  function onAmount(v: string) {
    set({ amount: v });
    if (splitOn) setSplits((s) => rebalance(s, parseAmountInput(v)));
  }

  function toggleSplit() {
    const on = !splitOn;
    splitsTouched.current = true;
    setSplitOn(on);
    if (on && !splits.length) setSplits(rebalance([{ name: '', amount: '', manual: false }], total));
  }

  const typeChips = (
    <Chips>
      {(['DEBIT', 'CREDIT', 'REFUND'] as TxType[]).map((t) => (
        <Chip key={t} label={t === 'DEBIT' ? 'Debit' : t === 'CREDIT' ? 'Credit' : 'Refund'} selected={type === t} onPress={() => changeType(t)} />
      ))}
    </Chips>
  );

  return (
    <View>
      {editing ? (
        <Ledger>
          <FormRow label="Amount ₹">
            <RowInput mono value={amount} keyboardType="decimal-pad" onChangeText={onAmount} />
          </FormRow>
          <FormRow label={whoLabel}>
            <RowInput value={merchant} onChangeText={(v) => set({ merchant: v })} placeholder="Shop or person" />
          </FormRow>
          <FormRow label="Date">
            <RowInput mono value={date} onChangeText={(v) => set({ date: v })} placeholder="YYYY-MM-DD" />
          </FormRow>
          <FormRow label="Time (24h)">
            <RowInput mono value={time} onChangeText={(v) => set({ time: v })} placeholder="HH:MM" />
          </FormRow>
          <FormRow label="Type" onPress={() => setTypeOpen(!typeOpen)} last={!typeOpen}>
            <T semi>{typeName} ▾</T>
          </FormRow>
          {typeOpen ? <View style={{ paddingHorizontal: 12, paddingTop: 8, paddingBottom: 2 }}>{typeChips}</View> : null}
        </Ledger>
      ) : (
        <>
          {typeChips}
          <Field label="Amount ₹" value={amount} keyboardType="decimal-pad" onChangeText={onAmount} style={{ fontSize: 26, fontFamily: Fonts.monoSemi, paddingVertical: 10 }} />
          <Field label={type === 'DEBIT' ? 'Paid to' : 'Received from'} value={merchant} onChangeText={(v) => set({ merchant: v })} placeholder="Shop or person" />
          <Row style={{ gap: 8 }}>
            <View style={{ flex: 1 }}>
              <Field label="Date (YYYY-MM-DD)" value={date} onChangeText={(v) => set({ date: v })} style={{ fontFamily: Fonts.mono }} />
            </View>
            <View style={{ flex: 1 }}>
              <Field label="Time (HH:MM, 24h)" value={time} onChangeText={(v) => set({ time: v })} style={{ fontFamily: Fonts.mono }} />
            </View>
          </Row>
        </>
      )}

      <Ledger style={{ paddingHorizontal: 12, paddingTop: 10, paddingBottom: 6 }}>
        {type === 'DEBIT' && !cat?.skip_totals ? (
          <>
            <T semi sub size={12} style={{ marginBottom: 6 }}>Need or want?</T>
            <NeedWantStamps value={needWant} onChange={(v) => set({ needWant: v })} />
          </>
        ) : null}
        <T semi sub size={12} style={{ marginBottom: 6 }}>{type === 'DEBIT' ? 'Category' : 'Source'}</T>
        <Chips>
          {shown.map((x) => (
            <Chip
              key={x.id}
              label={x.name}
              selected={x.id === categoryId}
              onPress={() => {
                set({ categoryId: categoryId === x.id ? null : x.id });
                setSettleFriend(null);
              }}
            />
          ))}
          {hidden > 0 ? <Chip label={`${hidden} more`} onPress={() => setAllCats(true)} /> : null}
        </Chips>

        {type === 'DEBIT' && cat?.role === 'SENT_TO_FRIEND' && (iOwe.length || settledBefore) ? (
          <>
            <T semi sub size={12} style={{ marginBottom: 6 }}>Paying back a friend you owe?</T>
            {settledBefore ? <T sub size={13}>Now settled with {settledBefore}.</T> : null}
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
            <T semi sub size={12} style={{ marginBottom: 6 }}>Who paid you back?</T>
            {settledBefore ? <T sub size={13}>Now settled with {settledBefore}.</T> : null}
            {theyOwe.length === 0 && !settledBefore ? <T sub>Nobody owes you right now.</T> : null}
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
      </Ledger>

      <Ledger>
        {type === 'DEBIT' ? (
          <FormRow label="Split" onPress={toggleSplit}>
            <T semi>{splitOn ? 'On. Tap to turn off' : 'With nobody'}</T>
          </FormRow>
        ) : null}
        {splitOn && type === 'DEBIT' ? (
          <View style={{ padding: 12, borderBottomWidth: 1, borderBottomColor: c.border }}>
            <T sub size={13} style={{ marginBottom: 6 }}>Each friend owes you (your share: {formatMoney(myShare)})</T>
            {splits.map((r, i) => (
              <Row key={i} style={{ gap: 6 }}>
                <View style={{ flex: 1.4 }}>
                  <Field
                    value={r.name}
                    placeholder="Friend name"
                    onChangeText={(v) => editSplits((s) => s.map((x, j) => (j === i ? { ...x, name: v } : x)))}
                  />
                </View>
                <View style={{ flex: 1 }}>
                  <Field
                    value={r.amount}
                    placeholder="₹"
                    keyboardType="decimal-pad"
                    onChangeText={(v) => editSplits((s) => s.map((x, j) => (j === i ? { ...x, amount: v, manual: true } : x)))}
                  />
                </View>
                <Btn
                  title="✕"
                  small
                  onPress={() => {
                    const next = rebalance(splits.filter((_, j) => j !== i), total);
                    editSplits(() => next);
                    if (!next.length) setSplitOn(false);
                  }}
                  style={{ marginBottom: 8 }}
                />
              </Row>
            ))}
            <Chips>
              <Chip label="+ Add friend" onPress={() => editSplits((s) => rebalance([...s, { name: '', amount: '', manual: false }], total))} />
              {friends
                .filter((f) => !used.has(f.toLowerCase()))
                .slice(0, 8)
                .map((f) => (
                  <Chip
                    key={f}
                    label={f}
                    onPress={() =>
                      editSplits((s) => {
                        const idx = s.findIndex((x) => !x.name.trim());
                        const next = idx >= 0 ? s.map((x, j) => (j === idx ? { ...x, name: f } : x)) : [...s, { name: f, amount: '', manual: false }];
                        return rebalance(next, total);
                      })
                    }
                  />
                ))}
            </Chips>
          </View>
        ) : null}
        <FormRow label="Note" last>
          <RowInput value={note} onChangeText={(v) => set({ note: v })} placeholder="Add a note" />
        </FormRow>
      </Ledger>

      {details}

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

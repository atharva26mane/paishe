import { router } from 'expo-router';
import React, { useState } from 'react';
import { Alert, ToastAndroid, View } from 'react-native';

import { askSeparate } from '../components/Alerts';
import { Btn, Card, Field, Row, Screen, Section, T } from '../components/ui';
import { loadUnclear, UnclearList } from '../components/Unclear';
import { sourceLabel } from '../lib/alerts';
import type { ListTx } from '../lib/db';
import { dayLabel, time12 } from '../lib/dates';
import { formatMoney, headline } from '../lib/money';
import PaisheNative from '../lib/native';
import { FlagItem, howLabel, JoinItem, leaveNameless, loadFlags, loadJoins, loadNameless, loadQuestions, Question, ReviewTx } from '../lib/review';
import { typeColor, useTheme } from '../lib/theme';
import { useData } from '../lib/useData';

/** Cards shown per section before "Show more". */
const PAGE = 20;

const why = (e: unknown) => String(e instanceof Error ? e.message : e);

/** Runs one answer at a time and says so if it failed: nothing is ever half changed. */
function useAnswer(onDone: () => void) {
  const [busy, setBusy] = useState(false);
  async function answer(work: () => Promise<void>) {
    if (busy) return;
    setBusy(true);
    try {
      await work();
    } catch (e) {
      Alert.alert('That did not work, nothing was changed', why(e));
    } finally {
      setBusy(false);
      onDone();
    }
  }
  return { busy, answer };
}

function More({ total, shown, onPress }: { total: number; shown: number; onPress: () => void }) {
  return total > shown ? <Btn title={`Show more (${total - shown} left)`} onPress={onPress} style={{ marginBottom: 10 }} /> : null;
}

/** One side of a comparison: amount, name, and each alert's source and time. */
function Side({ label, tx, details }: { label: string; tx: ReviewTx; details?: boolean }) {
  const { c } = useTheme();
  return (
    <View style={{ flex: 1, borderWidth: 1, borderColor: c.border, borderRadius: 4, padding: 8 }}>
      <T semi sub size={11.5}>{label}</T>
      <T mono semi size={17} color={typeColor(c, tx.type)}>{formatMoney(tx.amount_paise)}</T>
      <T sub size={12}>{tx.type === 'DEBIT' ? 'Money out' : tx.type === 'CREDIT' ? 'Money in' : 'Refund'}</T>
      <T semi size={14} style={{ marginTop: 2 }}>{tx.merchant ?? 'No name'}</T>
      {tx.account_last4 ? <T sub size={12}>A/c {tx.account_last4}</T> : null}
      {(tx.alerts.length ? tx.alerts : [null]).map((a) => (
        <View key={a?.id ?? 0} style={{ marginTop: 4 }}>
          <T size={12.5}>{a ? sourceLabel(a) : sourceLabel(tx)}</T>
          <T sub size={12}>
            {dayLabel(a?.received_at ?? tx.occurred_at)}, {time12(a?.received_at ?? tx.occurred_at)}
          </T>
        </View>
      ))}
      {tx.deleted_at != null ? <T semi size={12} color={c.warnText} style={{ marginTop: 4 }}>You deleted this one</T> : null}
      {details ? (
        <View style={{ marginTop: 6 }}>
          <T size={12.5}>{tx.category_name ?? (tx.type === 'DEBIT' ? 'No category' : 'No source')}</T>
          {tx.need_want ? <T size={12.5}>{tx.need_want === 'NEED' ? 'Need' : 'Want'}</T> : null}
          {tx.note ? <T size={12.5}>Note: {tx.note}</T> : null}
          {tx.splits.map((s) => (
            <T key={s.friend} size={12.5}>{s.friend} owes {formatMoney(s.amount_paise)}</T>
          ))}
        </View>
      ) : null}
    </View>
  );
}

/** "Same payment?" with every payment it could be. */
function QuestionCard({ item, onLater, onDone }: { item: Question; onLater: () => void; onDone: () => void }) {
  const { newer, candidates } = item;
  const { busy, answer } = useAnswer(onDone);
  // both have details that disagree: which ones to keep?
  const [clash, setClash] = useState<{ other: ReviewTx; fields: string[] } | null>(null);
  const many = candidates.length > 1;

  const same = (other: ReviewTx, keepId: number | null) =>
    answer(async () => {
      const r = await PaisheNative.decidePair(other.id, newer.id, true, keepId);
      if (r.result === 'conflict') return setClash({ other, fields: r.fields });
      setClash(null);
      ToastAndroid.show(r.result === 'joined' ? 'Joined. You can undo it below.' : 'This was already answered', ToastAndroid.SHORT);
    });

  const different = () =>
    answer(async () => {
      for (const other of candidates) await PaisheNative.decidePair(other.id, newer.id, false, null);
      ToastAndroid.show('Kept as separate payments', ToastAndroid.SHORT);
    });

  if (clash) {
    return (
      <Card>
        <T bold>Which details do you want to keep?</T>
        <T sub size={13} style={{ marginBottom: 8 }}>
          You filled these in differently: {clash.fields.join(', ')}. Blank details are filled from the other one.
        </T>
        <Row style={{ gap: 8, alignItems: 'stretch' }}>
          <Side label="Saved first" tx={clash.other} details />
          <Side label="Newer" tx={newer} details />
        </Row>
        <Row style={{ gap: 8, marginTop: 8 }}>
          <Btn title="Keep these" small primary disabled={busy} style={{ flex: 1 }} onPress={() => same(clash.other, clash.other.id)} />
          <Btn title="Keep these" small primary disabled={busy} style={{ flex: 1 }} onPress={() => same(clash.other, newer.id)} />
        </Row>
        <Btn title="Back" small disabled={busy} style={{ marginTop: 8 }} onPress={() => setClash(null)} />
      </Card>
    );
  }

  return (
    <Card>
      <T bold>Same payment?</T>
      <T sub size={13} style={{ marginBottom: 8 }}>
        {many ? `This alert could be any of ${candidates.length} payments. ` : ''}Counted once until you answer.
      </T>
      {many ? (
        <>
          <Row style={{ alignItems: 'stretch' }}>
            <Side label="This alert" tx={newer} />
          </Row>
          {candidates.map((x) => (
            <View key={x.id} style={{ marginTop: 8 }}>
              <Row style={{ alignItems: 'stretch' }}>
                <Side label="Saved payment" tx={x} />
              </Row>
              <Btn title={x.deleted_at != null ? 'Same as this one (stays deleted)' : 'Same as this one'} small primary disabled={busy} style={{ marginTop: 6 }} onPress={() => same(x, null)} />
            </View>
          ))}
        </>
      ) : (
        <>
          <Row style={{ gap: 8, alignItems: 'stretch' }}>
            <Side label="Saved first" tx={candidates[0]} />
            <Side label="Newer" tx={newer} />
          </Row>
          <Btn
            title={candidates[0].deleted_at != null ? 'Same payment (stays deleted)' : 'Same payment'}
            small
            primary
            disabled={busy}
            style={{ marginTop: 8 }}
            onPress={() => same(candidates[0], null)}
          />
        </>
      )}
      <Row style={{ gap: 8, marginTop: 8 }}>
        <Btn title={many ? 'Different from all' : 'Different payments'} small disabled={busy} style={{ flex: 1 }} onPress={different} />
        <Btn title="Decide later" small disabled={busy} style={{ flex: 1 }} onPress={onLater} />
      </Row>
    </Card>
  );
}

function FlagCard({ item, onDone }: { item: FlagItem; onDone: () => void }) {
  const { busy, answer } = useAnswer(onDone);
  const unknown = item.kind === 'UNKNOWN_SENDER';
  const resolve = (keep: boolean) => answer(async () => void (await PaisheNative.resolveFlag(item.tx_id, item.kind, keep)));
  return (
    <Card>
      <T bold>{unknown ? 'Did this money really come in?' : 'These two don’t agree'}</T>
      <T sub size={13} style={{ marginBottom: 8 }}>
        {unknown
          ? 'The message is from a sender Paishe does not know. Anyone can send such an SMS, so check your bank. Not counted until you answer.'
          : 'Both have the same ref number, but the amount or the account differs. Both are counted until you remove one.'}
      </T>
      <Row style={{ gap: 8, alignItems: 'stretch' }}>
        {item.other ? <Side label="Saved first" tx={item.other} /> : null}
        <Side label={item.other ? 'Newer' : 'The alert'} tx={item.tx} />
      </Row>
      {item.tx.alerts[0]?.raw_text ? <T mono size={12} style={{ marginTop: 8 }}>{item.tx.alerts[0].raw_text}</T> : null}
      <Row style={{ gap: 8, marginTop: 8, flexWrap: 'wrap' }}>
        <Btn title={unknown ? 'Yes, it is real' : 'Both are right'} small primary disabled={busy} onPress={() => resolve(true)} />
        <Btn
          title={unknown ? 'No, remove it' : 'Remove the newer one'}
          small
          disabled={busy}
          onPress={() =>
            Alert.alert('Remove this payment?', headline(item.tx.type, item.tx.amount_paise, item.tx.merchant), [
              { text: 'Cancel', style: 'cancel' },
              { text: 'Remove', style: 'destructive', onPress: () => resolve(false) },
            ])
          }
        />
        <Btn title="Open it" small disabled={busy} onPress={() => router.push(`/tx/${item.tx_id}`)} />
      </Row>
    </Card>
  );
}

function NameCard({ tx, onDone }: { tx: ListTx; onDone: () => void }) {
  const { busy, answer } = useAnswer(onDone);
  const [name, setName] = useState('');
  return (
    <Card>
      <T semi>{formatMoney(tx.amount_paise)} {tx.type === 'DEBIT' ? 'paid, to whom?' : 'came in, from whom?'}</T>
      <T sub size={12.5} style={{ marginBottom: 6 }}>
        {dayLabel(tx.occurred_at)}, {time12(tx.occurred_at)} · {sourceLabel(tx)}
      </T>
      <Field value={name} onChangeText={setName} placeholder="Shop or person" />
      <Row style={{ gap: 8, flexWrap: 'wrap' }}>
        <Btn
          title="Save name"
          small
          primary
          disabled={busy || !name.trim()}
          onPress={() =>
            answer(async () => {
              await PaisheNative.setName(tx.id, name.trim());
            })
          }
        />
        <Btn title="Leave blank" small disabled={busy} onPress={() => answer(async () => void (await leaveNameless(tx.id)))} />
        <Btn title="Open it" small disabled={busy} onPress={() => router.push(`/tx/${tx.id}`)} />
      </Row>
    </Card>
  );
}

function JoinCard({ item, onDone }: { item: JoinItem; onDone: () => void }) {
  const { busy, answer } = useAnswer(onDone);
  const joinId = item.joinId;

  function undo() {
    // joined by him: it can also go back to being a question. Joined by number: only he can know they are two.
    if (item.separateId != null && item.how !== 'YOU') return askSeparate(item.separateId, onDone);
    const sep = item.separateId;
    Alert.alert('Take these two apart?', 'Both payments come back as they were.', [
      { text: 'Cancel', style: 'cancel' },
      ...(joinId != null ? [{ text: 'Ask me again', onPress: () => void answer(async () => void (await PaisheNative.undoJoin(joinId))) }] : []),
      ...(sep != null ? [{ text: 'They are two payments', onPress: () => void answer(async () => void (await PaisheNative.separate(sep))) }] : []),
    ]);
  }

  const other = item.drop ?? null;
  return (
    <Card>
      <T semi size={14}>{headline(item.keep.type, item.keep.amount_paise, item.keep.merchant)}</T>
      <T sub size={12.5}>
        Joined with:{' '}
        {other
          ? `${other.merchant ?? 'no name'}, ${[...new Set(other.alerts.map(sourceLabel))].join(', ') || sourceLabel(other)}, ${dayLabel(other.occurred_at)}, ${time12(other.occurred_at)}`
          : item.alert
            ? `${sourceLabel(item.alert)}, ${dayLabel(item.alert.received_at)}, ${time12(item.alert.received_at)}`
            : ''}
      </T>
      <T sub size={12.5}>
        {howLabel(item.how)} · {dayLabel(item.at)}
        {item.keep.deleted_at != null ? ' · deleted' : ''}
      </T>
      <Btn title="Undo" small disabled={busy} style={{ marginTop: 6, alignSelf: 'flex-start' }} onPress={undo} />
    </Card>
  );
}

/** Everything Paishe was not sure about, and every join, which can be undone. Notifications open this screen. */
export default function Review() {
  const { data, error, reload } = useData(async () => {
    const [questions, flags, nameless, unclear, joins] = await Promise.all([loadQuestions(), loadFlags(), loadNameless(), loadUnclear(), loadJoins()]);
    return { questions, flags, nameless, unclear, joins };
  });
  // "Decide later": out of the way until the screen is opened again. Still counted on Home.
  const [later, setLater] = useState<number[]>([]);
  const [shown, setShown] = useState({ same: PAGE, names: PAGE, joins: PAGE });
  const [showJoins, setShowJoins] = useState(false);

  if (!data) return <Screen><T>{error ? `Could not open this list. ${error}` : 'Loading…'}</T></Screen>;
  const open = data.questions.filter((x) => !later.includes(x.newer.id));
  const waiting = data.questions.length - open.length;
  const unclear = data.unclear.reduce((n, g) => n + g.items.length, 0);
  const left = data.questions.length + data.flags.length + data.nameless.length + unclear;

  return (
    <Screen>
      <T sub size={14}>
        Paishe never guesses. What it was not sure about waits here, and possible repeats are counted once until you answer.
      </T>
      {left === 0 ? <T style={{ marginTop: 12 }}>Nothing to review.</T> : null}

      {data.questions.length ? <Section title={`Same payment? (${data.questions.length})`} /> : null}
      {open.slice(0, shown.same).map((x) => (
        <QuestionCard key={x.newer.id} item={x} onLater={() => setLater((l) => [...l, x.newer.id])} onDone={reload} />
      ))}
      <More total={open.length} shown={shown.same} onPress={() => setShown((s) => ({ ...s, same: s.same + PAGE }))} />
      {waiting ? <Btn title={`Show the ${waiting} you left for later`} small onPress={() => setLater([])} style={{ alignSelf: 'flex-start', marginBottom: 10 }} /> : null}

      {data.flags.length ? <Section title={`Check these (${data.flags.length})`} /> : null}
      {data.flags.map((x) => (
        <FlagCard key={`${x.tx_id}-${x.kind}`} item={x} onDone={reload} />
      ))}

      {unclear ? <Section title={`Amount, or money in or out, is not clear (${unclear})`} /> : null}
      <UnclearList groups={data.unclear} />

      {data.nameless.length ? <Section title={`No name (${data.nameless.length})`} /> : null}
      {data.nameless.slice(0, shown.names).map((x) => (
        <NameCard key={x.id} tx={x} onDone={reload} />
      ))}
      <More total={data.nameless.length} shown={shown.names} onPress={() => setShown((s) => ({ ...s, names: s.names + PAGE }))} />

      <Section title={`Joined payments (${data.joins.length})`} />
      {data.joins.length === 0 ? <T sub size={13}>Nothing was joined yet.</T> : null}
      {data.joins.length ? <Btn title={showJoins ? 'Hide' : 'Show, and undo'} small onPress={() => setShowJoins(!showJoins)} style={{ alignSelf: 'flex-start', marginBottom: 10 }} /> : null}
      {showJoins ? (
        <>
          {data.joins.slice(0, shown.joins).map((x) => (
            <JoinCard key={x.key} item={x} onDone={reload} />
          ))}
          <More total={data.joins.length} shown={shown.joins} onPress={() => setShown((s) => ({ ...s, joins: s.joins + PAGE }))} />
        </>
      ) : null}
    </Screen>
  );
}

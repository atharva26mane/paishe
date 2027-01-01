import { router } from 'expo-router';
import React, { useEffect } from 'react';
import { Pressable, ScrollView, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Ledger, LeaderRow } from '../../components/ledger';
import { Banner, Btn, Card, Row, T } from '../../components/ui';
import { UnderReview } from '../../components/UnderReview';
import { getSetting, ListTx, listTransactions, owedTotals, pendingCount, q, setSetting, totals } from '../../lib/db';
import { monthName, monthRange, shortDate, startOfDay, endOfDay, time12 } from '../../lib/dates';
import { formatMoney } from '../../lib/money';
import PaisheNative from '../../lib/native';
import { reviewCounts } from '../../lib/review';
import { ImportRow, startScan } from '../../lib/scan';
import { getStatus, LISTENER_WAIT_MS, listenerDropped, missingCount } from '../../lib/setup';
import { typeColor, useTheme } from '../../lib/theme';
import { useData } from '../../lib/useData';

function CountBox({ label, value, onPress }: { label: string; value: number; onPress: () => void }) {
  const { c } = useTheme();
  const warn = value > 0;
  return (
    <Pressable
      accessibilityRole="button"
      onPress={onPress}
      style={({ pressed }) => ({
        opacity: pressed ? 0.6 : 1,
        flex: 1,
        flexDirection: 'row',
        alignItems: 'center',
        justifyContent: 'space-between',
        minHeight: 46,
        paddingHorizontal: 12,
        borderRadius: 4,
        backgroundColor: warn ? c.warnBg : c.card,
        borderWidth: 1,
        borderColor: warn ? c.warnBg : c.border,
      })}>
      <T semi size={14} color={warn ? c.warnText : c.text}>
        {label}
      </T>
      <T mono semi size={14} color={warn ? c.warnText : c.sub}>
        {value}
      </T>
    </Pressable>
  );
}

function TodayRow({ tx }: { tx: ListTx }) {
  const { c } = useTheme();
  const bits = [
    tx.category_name ?? (tx.type === 'DEBIT' ? 'No category' : 'No source'),
    tx.need_want === 'NEED' ? 'Need' : tx.need_want === 'WANT' ? 'Want' : null,
  ]
    .filter(Boolean)
    .join(' · ');
  const held = !!tx.held;
  const pending = held || tx.status === 'PENDING';
  return (
    <Pressable
      onPress={() => router.push(`/tx/${tx.id}`)}
      style={({ pressed }) => ({
        opacity: pressed ? 0.6 : 1,
        flexDirection: 'row',
        alignItems: 'center',
        minHeight: 50,
        paddingHorizontal: 12,
        borderBottomWidth: 1,
        borderBottomColor: c.border,
        backgroundColor: pending ? c.warnBg : c.card,
      })}>
      <T mono sub size={11} style={{ width: 66 }}>
        {time12(tx.occurred_at)}
      </T>
      <View style={{ flex: 1, marginRight: 8 }}>
        <T semi size={14} numberOfLines={1}>
          {tx.merchant ?? (tx.type === 'DEBIT' ? 'Payment' : tx.type === 'CREDIT' ? 'Money in' : 'Refund')}
        </T>
        <T size={12} sub={!pending} color={pending ? c.warnText : undefined} numberOfLines={1}>
          {held ? 'Under review, not counted yet' : pending ? 'Needs details' : bits}
        </T>
      </View>
      <T mono color={typeColor(c, tx.type)}>
        {tx.type === 'DEBIT' ? '' : '+'}
        {formatMoney(tx.amount_paise)}
      </T>
    </Pressable>
  );
}

export default function Home() {
  const { c } = useTheme();
  const insets = useSafeAreaInsets();
  const { data, error, reload } = useData(async () => {
    const r = monthRange();
    const now = new Date();
    const [t, pending, review, o, today] = await Promise.all([
      totals(r.from, r.to),
      pendingCount(),
      reviewCounts(),
      owedTotals(),
      listTransactions({ from: startOfDay(now), to: endOfDay(now) }),
    ]);
    let missing = 0;
    let dropped = false;
    try {
      const s = getStatus();
      missing = missingCount(s);
      dropped = listenerDropped(s);
    } catch {}
    const scan = await q<ImportRow>("SELECT * FROM imports ORDER BY id DESC LIMIT 1");
    const offer = scan.length === 0 && (await getSetting('history_offer')) !== 'done';
    return { t, pending, review, o, today, day: shortDate(now.getTime()), missing, dropped, scan: scan[0] ?? null, offer };
  });

  // an unfinished old-messages scan continues when the app opens
  useEffect(() => {
    PaisheNative.scanResume().catch(() => {});
  }, []);

  // Android connects the notification reader shortly after the app starts: look again once it should be there
  useEffect(() => {
    const t = setTimeout(reload, LISTENER_WAIT_MS + 1000);
    return () => clearTimeout(t);
  }, [reload]);

  return (
    <View style={{ flex: 1, backgroundColor: c.bg, paddingTop: insets.top }}>
      <ScrollView style={{ flex: 1 }} contentContainerStyle={{ padding: 14 }} keyboardShouldPersistTaps="handled">
        <Row style={{ marginBottom: 12 }}>
          <View style={{ flex: 1 }}>
            <T bold size={22}>Paishe</T>
            <T sub size={12.5}>Passbook, {monthName()}</T>
          </View>
          <Pressable
            accessibilityRole="button"
            onPress={() => router.push('/insights')}
            style={({ pressed }) => ({ opacity: pressed ? 0.6 : 1, minHeight: 44, justifyContent: 'center', paddingHorizontal: 14, borderWidth: 1, borderColor: c.border, borderRadius: 4 })}>
            <T semi size={14} color={c.accent}>Insights</T>
          </Pressable>
        </Row>

        {data && data.missing > 0 ? (
          <Banner text={`⚠ ${data.missing} permission${data.missing > 1 ? 's' : ''} missing. Tap to open the setup checklist.`} onPress={() => router.push('/setup')} />
        ) : null}
        {data?.dropped ? (
          <Banner text="⚠ Android has stopped Paishe from reading app alerts. Tap to see how to turn it back on." onPress={() => router.push('/setup')} />
        ) : null}
        {error ? <Banner text={`⚠ Paishe could not read your data, so the figures here are not right. ${error}`} /> : null}
        {data?.scan?.status === 'SCANNING' ? (
          <Banner
            text={`Reading old messages: ${data.scan.checked.toLocaleString('en-IN')} of ${data.scan.total_estimate.toLocaleString('en-IN')}. Tap to see.`}
            onPress={() => router.push('/history-scan')}
          />
        ) : null}
        {data?.scan?.status === 'READY' ? (
          <Banner text="Old messages are read. Tap to check them before saving." onPress={() => router.push('/history-scan')} />
        ) : null}
        {data?.offer ? (
          <Card>
            <T bold>Add your old payments?</T>
            <T size={14} style={{ marginTop: 4 }}>
              Paishe can read your old bank SMS once, offline, and show you what it found before saving. No popups for old
              messages. Personal chats are skipped.
            </T>
            <Row style={{ gap: 8, marginTop: 8 }}>
              <Btn title="Scan old messages" primary small onPress={() => startScan().then((ok) => ok && router.push('/history-scan'))} />
              <Btn title="Not now" small onPress={() => setSetting('history_offer', 'done').then(reload)} />
            </Row>
          </Card>
        ) : null}

        <Ledger accentTop style={{ paddingHorizontal: 14, paddingVertical: 8 }}>
          <LeaderRow label="Spent" value={formatMoney(data?.t.spent ?? 0)} color={c.debit} />
          <LeaderRow label="Earned" value={formatMoney(data?.t.earned ?? 0)} color={c.credit} />
          <LeaderRow label="Refunds" value={formatMoney(data?.t.refunds ?? 0)} color={c.refund} />
          <LeaderRow label="Kept" value={formatMoney(data?.t.kept ?? 0)} />
          <UnderReview totals={data?.t} />
        </Ledger>

        <Row style={{ gap: 8, marginBottom: 8 }}>
          <CountBox label="Pending" value={data?.pending ?? 0} onPress={() => router.push('/pending')} />
          <CountBox label="Needs review" value={data?.review.total ?? 0} onPress={() => router.push('/review')} />
        </Row>

        <Ledger>
          <Pressable
            onPress={() => router.push('/owed')}
            style={({ pressed }) => ({ opacity: pressed ? 0.6 : 1, flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', justifyContent: 'space-between', minHeight: 46, paddingHorizontal: 12, paddingVertical: 6 })}>
            <Row style={{ gap: 6 }}>
              <T size={13.5}>Owed to you</T>
              <T mono semi size={13.5}>{formatMoney(data?.o.theyOwe ?? 0)}</T>
            </Row>
            <Row style={{ gap: 6 }}>
              <T size={13.5}>You owe</T>
              <T mono semi size={13.5}>{formatMoney(data?.o.iOwe ?? 0)}</T>
              <T sub>›</T>
            </Row>
          </Pressable>
        </Ledger>

        <Ledger>
          <Row style={{ paddingHorizontal: 12, paddingVertical: 8, borderBottomWidth: 2, borderBottomColor: c.text }}>
            <T semi sub size={11.5} style={{ width: 66 }}>Time</T>
            <T semi sub size={11.5} style={{ flex: 1 }}>Today{data ? `, ${data.day}` : ''}</T>
            <T semi sub size={11.5}>Amount</T>
          </Row>
          {(data?.today ?? []).map((tx) => (
            <TodayRow key={tx.id} tx={tx} />
          ))}
          {data && data.today.length === 0 ? <T sub size={13} style={{ padding: 12 }}>No payments today yet.</T> : null}
        </Ledger>
      </ScrollView>
      <Row style={{ gap: 8, paddingHorizontal: 14, paddingVertical: 8 }}>
        <Btn title="Copy for AI" primary onPress={() => router.push('/ai-copy')} style={{ flex: 1 }} />
        <Btn title="Paste AI reply" onPress={() => router.push('/ai-paste')} style={{ flex: 1 }} />
      </Row>
    </View>
  );
}

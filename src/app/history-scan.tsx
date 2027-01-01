import { router } from 'expo-router';
import React, { useEffect, useState } from 'react';
import { Alert, View } from 'react-native';

import { RuleRow } from '../components/ledger';
import { Btn, Card, ListRow, Row, Screen, Section, T } from '../components/ui';
import { q } from '../lib/db';
import { shortDate } from '../lib/dates';
import { formatMoney } from '../lib/money';
import PaisheNative, { ImportResult, ScanPreview } from '../lib/native';
import { ImportRow, startScan } from '../lib/scan';
import { useTheme } from '../lib/theme';
import { useData } from '../lib/useData';

const n = (x: number) => x.toLocaleString('en-IN');

function Progress({ done, total }: { done: number; total: number }) {
  const { c } = useTheme();
  const pct = total > 0 ? Math.min(1, done / total) : 0;
  return (
    <View style={{ height: 12, borderRadius: 6, backgroundColor: c.chip, overflow: 'hidden', marginVertical: 8 }}>
      <View style={{ height: 12, width: `${Math.round(pct * 100)}%`, backgroundColor: c.accent }} />
    </View>
  );
}

export default function HistoryScan() {
  const { c } = useTheme();
  const [previewData, setPreview] = useState<ScanPreview | null>(null);
  const [done, setDone] = useState<ImportResult | null>(null);
  const [busy, setBusy] = useState(false);

  const { data, reload } = useData(async () => {
    const imports = await q<ImportRow>('SELECT * FROM imports ORDER BY id DESC');
    const counts = await q<{ unnamed: number; unrec: number }>(
      `SELECT (SELECT COUNT(*) FROM payments WHERE category_id IS NULL AND name_key IS NOT NULL AND held=0) AS unnamed,
              (SELECT COUNT(*) FROM unrecognized WHERE status='OPEN') AS unrec`,
    );
    return { imports, counts: counts[0] };
  });
  const active = data?.imports.find((i) => i.status === 'SCANNING' || i.status === 'READY');

  // keep a scan moving (resumes it if the app was closed half way) and refresh the progress bar
  useEffect(() => {
    if (active?.status !== 'SCANNING') return;
    PaisheNative.scanResume();
    const t = setInterval(reload, 1500);
    return () => clearInterval(t);
  }, [active?.status, active?.id, reload]);

  useEffect(() => {
    if (active?.status === 'READY') {
      PaisheNative.scanPreview(active.id).then(setPreview).catch((e) => Alert.alert('Could not read the scan', String(e)));
    }
  }, [active?.status, active?.id]);
  const preview = active?.status === 'READY' && previewData?.importId === active.id ? previewData : null;

  async function doImport() {
    if (!active) return;
    setBusy(true);
    try {
      const r = await PaisheNative.scanImport(active.id);
      setDone(r);
      setPreview(null);
      reload();
    } catch (e) {
      Alert.alert('Import failed, nothing was saved', String(e));
    } finally {
      setBusy(false);
    }
  }

  function undo(imp: ImportRow) {
    Alert.alert(
      'Undo this import?',
      `Removes the ${n(imp.new_count)} payments and the not-understood messages it added. Payments you edited by hand stay.`,
      [
        { text: 'Cancel', style: 'cancel' },
        {
          text: 'Undo import',
          style: 'destructive',
          onPress: async () => {
            const r = await PaisheNative.scanUndo(imp.id);
            setDone(null);
            Alert.alert('Import undone', `Removed ${n(r.removed)} payments.${r.kept ? ` Kept ${n(r.kept)} you edited.` : ''}`);
            reload();
          },
        },
      ],
    );
  }

  if (!data) return <Screen><T>Loading…</T></Screen>;

  return (
    <Screen>
      {active?.status === 'SCANNING' ? (
        <Card>
          <T bold size={16}>Reading old messages…</T>
          <Progress done={active.checked} total={active.total_estimate} />
          <T sub>
            {n(active.checked)} of {n(active.total_estimate)} messages checked
          </T>
          <T sub size={13} style={{ marginTop: 6 }}>
            You can close Paishe: it carries on, or continues next time you open it. Old messages never show popups or reminders.
          </T>
          {active.error ? <T color={c.danger} size={13}>Last problem: {active.error}</T> : null}
          <Btn title="Cancel scan" small style={{ marginTop: 10, alignSelf: 'flex-start' }} onPress={() => PaisheNative.scanCancel(active.id).then(reload)} />
        </Card>
      ) : null}

      {active?.status === 'READY' ? (
        <Card>
          <T bold size={16} style={{ marginBottom: 6 }}>Check before saving</T>
          {!preview ? (
            <T sub>Working out what is new…</T>
          ) : (
            <>
              <RuleRow label="Messages checked" value={n(preview.checked)} />
              <RuleRow label="Payments found" value={n(preview.found)} />
              <RuleRow label="Dates" value={preview.from ? `${shortDate(preview.from)} – ${shortDate(preview.to ?? preview.from)}` : '–'} />
              <RuleRow label="Spent" value={formatMoney(preview.spent)} color={c.debit} />
              <RuleRow label="Earned" value={formatMoney(preview.earned)} color={c.credit} />
              <RuleRow label="Refunds" value={formatMoney(preview.refunds)} color={c.refund} />
              <RuleRow label="Already in Paishe" value={n(preview.already)} />
              <RuleRow label="Not understood" value={n(preview.notUnderstood)} />
              {preview.toReview ? <RuleRow label="Of the new ones, maybe already saved" value={n(preview.toReview)} /> : null}
              <RuleRow label="New payments to add" value={n(preview.newCount)} strong last />
              <T sub size={12} style={{ marginTop: 4 }}>
                Totals are for the new payments, without self transfers and failed + reversed payments ({n(preview.leftOut)}).{' '}
                {preview.toReview ? 'Ones that may already be saved go to Needs review and count only after you answer. ' : ''}
                {n(preview.personal)} personal chats were skipped and not read.
              </T>
              <T sub size={12} style={{ marginTop: 4 }}>
                New payments are saved as &quot;Imported&quot;, not Pending. A backup is made on the phone first.
              </T>
              <Row style={{ gap: 8, marginTop: 12 }}>
                <Btn title="Cancel" disabled={busy} onPress={() => PaisheNative.scanCancel(active.id).then(reload)} style={{ flex: 1 }} />
                <Btn title={busy ? 'Saving…' : 'Import'} primary disabled={busy} onPress={doImport} style={{ flex: 2 }} />
              </Row>
            </>
          )}
        </Card>
      ) : null}

      {done ? (
        <Card>
          <T bold size={16}>Imported {n(done.imported)} payments</T>
          <T sub size={13}>
            {n(done.already)} were already in Paishe. {n(done.unrecognized)} went to Not understood.
          </T>
          {!done.backupPath ? (
            <T size={13} color={c.danger} style={{ marginTop: 4 }}>
              The backup on the phone could not be made this time (is the storage full?). You can still undo this import below.
            </T>
          ) : null}
        </Card>
      ) : null}

      {!active ? (
        <Card>
          <T bold size={16}>Scan old messages</T>
          <T size={14} style={{ marginTop: 4 }}>
            Paishe reads every SMS on your phone once, offline, and picks out the real payments. You check the numbers before
            anything is saved. Personal chats are skipped and never saved. Scanning again never adds the same SMS twice.
          </T>
          <Btn
            title={data.imports.some((i) => i.status === 'IMPORTED') ? 'Scan old messages again' : 'Scan old messages'}
            primary
            style={{ marginTop: 10 }}
            onPress={() => startScan().then(reload)}
          />
        </Card>
      ) : null}

      {data.imports.some((i) => i.status === 'IMPORTED') ? (
        <>
          <Section title="Next" />
          <Card style={{ padding: 0, overflow: 'hidden' }}>
            <ListRow
              title={`Pick a category once per name (${n(data.counts.unnamed)} payments)`}
              subtitle="Biggest first. One tap fills all payments of that name"
              onPress={() => router.push('/name-categories')}
            />
            <ListRow title="Join names that are the same shop" subtitle="Like SWIGGY and Swiggy Ltd. You confirm each one" onPress={() => router.push('/name-joins')} />
            <ListRow title="Insights" subtitle="By name, month, category and bank" onPress={() => router.push('/insights')} />
            <ListRow title={`Not understood (${n(data.counts.unrec)})`} subtitle="Grouped by format: one fix covers many" onPress={() => router.push('/unrecognized')} />
          </Card>
        </>
      ) : null}

      {data.imports.filter((i) => i.status === 'IMPORTED' || i.status === 'UNDONE').length ? <Section title="Past imports" /> : null}
      {data.imports
        .filter((i) => i.status === 'IMPORTED' || i.status === 'UNDONE')
        .map((i) => (
          <Card key={i.id}>
            <T bold>
              {shortDate(i.imported_at ?? i.started_at)} · {n(i.new_count)} payments
            </T>
            <T sub size={13}>
              {n(i.checked)} messages checked · {n(i.already_count)} already in Paishe · {n(i.unrec_count)} not understood
            </T>
            {i.status === 'UNDONE' ? (
              <T sub size={13}>Undone{i.kept_count ? ` (kept ${n(i.kept_count)} you edited)` : ''}</T>
            ) : (
              <Btn title="Undo this import" small danger style={{ marginTop: 8, alignSelf: 'flex-start' }} onPress={() => undo(i)} />
            )}
          </Card>
        ))}
    </Screen>
  );
}

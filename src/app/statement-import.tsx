import { File } from 'expo-file-system';
import { router, useLocalSearchParams } from 'expo-router';
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, View } from 'react-native';

import { Ledger, RuleRow } from '../components/ledger';
import { Btn, Card, Chip, Chips, Field, ListRow, Screen, Section, T } from '../components/ui';
import { q } from '../lib/db';
import { shortDate, time12 } from '../lib/dates';
import { formatMoney } from '../lib/money';
import {
  APP_NAME,
  openProblem,
  PaisheStatement,
  STATEMENT_MIME_TYPES,
  StatementImportResult,
  StatementImportRow,
  StatementOpenResult,
} from '../lib/statement';
import { useData } from '../lib/useData';
import { useTheme } from '../lib/theme';

/**
 * Import a PhonePe or Google Pay statement (PDF, Excel or CSV), fully offline.
 * Two ways in: Settings → Import statement, or Android Share → Paishe.
 * A password, if the file has one, is only used to open the file and is never saved.
 */
export default function StatementImportScreen() {
  const { c } = useTheme();
  const params = useLocalSearchParams<{ path?: string; error?: string }>();
  const [path, setPath] = useState<string | null>(params.path ?? null);
  const [busy, setBusy] = useState(false);
  const [needsPassword, setNeedsPassword] = useState(false);
  const [password, setPassword] = useState('');
  const [problem, setProblem] = useState<string | null>(
    params.error === 'TOO_BIG' || params.error === 'CANT_OPEN' ? openProblem(params.error) : null,
  );
  const [opened, setOpened] = useState<StatementOpenResult | null>(null);
  const [addPossible, setAddPossible] = useState<Set<number>>(new Set());
  const [done, setDone] = useState<StatementImportResult | null>(null);
  const openedOnce = useRef(false);
  const past = useData(() => q<StatementImportRow>('SELECT * FROM statement_imports ORDER BY id DESC LIMIT 20'));

  const open = useCallback(async (p: string, pw: string | null) => {
    setBusy(true);
    setProblem(null);
    try {
      const r = await PaisheStatement.open(p, pw);
      if (r.status === 'OK') {
        setNeedsPassword(false);
        setAddPossible(new Set());
        setDone(null);
        setOpened(r);
      } else if (r.status === 'NEEDS_PASSWORD' || r.status === 'WRONG_PASSWORD') {
        setNeedsPassword(true);
        setProblem(openProblem(r.status));
      } else {
        setProblem(openProblem(r.status));
      }
    } catch (e) {
      setProblem(String(e instanceof Error ? e.message : e));
    } finally {
      // Never keep the password around, whatever happened.
      setPassword('');
      setBusy(false);
    }
  }, []);

  // A shared file arrives with its path: open it straight away.
  useEffect(() => {
    if (path && !openedOnce.current) {
      openedOnce.current = true;
      open(path, null);
    }
  }, [path, open]);

  // Leaving the screen deletes the copied file.
  useEffect(() => () => void PaisheStatement.discard(), []);

  async function pick() {
    setProblem(null);
    try {
      const r = await File.pickFileAsync({ mimeTypes: STATEMENT_MIME_TYPES });
      if (r.canceled || !r.result) return;
      await PaisheStatement.discard();
      setOpened(null);
      setNeedsPassword(false);
      openedOnce.current = true;
      const p = await PaisheStatement.copyIn(r.result.uri);
      setPath(p);
      await open(p, null);
    } catch (e) {
      const s = String(e instanceof Error ? e.message : e);
      if (/TOO_BIG/.test(s)) setProblem(openProblem('TOO_BIG'));
      else if (!/cancel/i.test(s)) setProblem(s);
    }
  }

  async function cancel() {
    await PaisheStatement.discard();
    if (router.canGoBack()) router.back();
    else router.replace('/');
  }

  async function importNow() {
    setBusy(true);
    setProblem(null);
    try {
      const r = await PaisheStatement.importNow([...addPossible]);
      setDone(r);
      setOpened(null);
      setPath(null);
      past.reload();
    } catch (e) {
      setProblem(String(e instanceof Error ? e.message : e));
    } finally {
      setBusy(false);
    }
  }

  function undo(i: StatementImportRow) {
    Alert.alert(
      'Undo this import?',
      `The ${i.new_count} payments it added are removed, except any you edited. Details it filled into payments you already had are put back.`,
      [
        { text: 'Cancel', style: 'cancel' },
        {
          text: 'Undo',
          style: 'destructive',
          onPress: async () => {
            const r = await PaisheStatement.undo(i.id);
            setDone(null);
            past.reload();
            Alert.alert('Import undone', `Removed ${r.removed} payments${r.kept ? `, kept ${r.kept} you edited` : ''}.`);
          },
        },
      ],
    );
  }

  return (
    <Screen>
      <Section title="PhonePe or Google Pay statement" />
      <Card>
        <T sub>
          Choose the statement file you downloaded from PhonePe or Google Pay (PDF, Excel or CSV). Paishe reads it on
          your phone. Nothing is sent anywhere.
        </T>
        <Btn title={path ? 'Choose another file' : 'Choose file'} onPress={pick} primary disabled={busy} style={{ marginTop: 10 }} />
      </Card>

      {needsPassword ? (
        <Card>
          <T bold>This file has a password</T>
          <T sub size={13} style={{ marginBottom: 8 }}>
            Paishe uses it only to open the file and never saves it.
          </T>
          <Field
            testID="statement-password"
            label="File password"
            value={password}
            onChangeText={setPassword}
            secureTextEntry
            autoCapitalize="none"
            autoCorrect={false}
            autoComplete="off"
            importantForAutofill="no"
            returnKeyType="done"
            onSubmitEditing={() => path && password && open(path, password)}
          />
          <Btn title="Open" primary onPress={() => path && open(path, password)} disabled={busy || !password} />
        </Card>
      ) : null}

      {problem ? (
        <Card>
          <T color={c.danger}>{problem}</T>
        </Card>
      ) : null}

      {busy ? (
        <Card>
          <T sub>Reading the file…</T>
        </Card>
      ) : null}

      {opened?.summary ? (
        <>
          <Preview r={opened} />
          {opened.possible && opened.possible.length ? (
            <Card>
              <T bold>Possible duplicates</T>
              <T sub size={13} style={{ marginBottom: 8 }}>
                Same amount and time as a payment already in Paishe, but no ref number to be sure. They are skipped unless
                you tap Add.
              </T>
              {opened.possible.map((p) => {
                const on = addPossible.has(p.line);
                return (
                  <ListRow
                    key={p.line}
                    title={`${formatMoney(p.amountPaise)} ${p.type === 'DEBIT' ? 'to' : 'from'} ${p.name ?? 'Unknown'}`}
                    subtitle={`${shortDate(p.time)} ${time12(p.time)}`}
                    right={
                      <Chips>
                        <Chip
                          label={on ? 'Adding' : 'Add'}
                          selected={on}
                          onPress={() =>
                            setAddPossible((s) => {
                              const n = new Set(s);
                              if (on) n.delete(p.line);
                              else n.add(p.line);
                              return n;
                            })
                          }
                        />
                      </Chips>
                    }
                  />
                );
              })}
            </Card>
          ) : null}
          <Btn
            title={`Import ${opened.summary.newCount + addPossible.size} payments`}
            primary
            disabled={busy || opened.summary.newCount + addPossible.size + opened.summary.detailsToFill === 0}
            onPress={importNow}
            style={{ marginTop: 6 }}
          />
          <T sub size={12} style={{ marginTop: 6 }}>
            Paishe makes a backup on your phone first. You can undo this import later.
          </T>
        </>
      ) : null}

      {done ? (
        <Card>
          <T bold>Imported</T>
          <T>
            Added {done.added} payments{done.filled ? `, filled missing details in ${done.filled}` : ''}. {done.already} were
            already in Paishe.
          </T>
          <Btn title="Pick a category once per name" style={{ marginTop: 10 }} onPress={() => router.push('/name-categories')} />
        </Card>
      ) : null}

      {!done ? <Btn title="Cancel" onPress={cancel} style={{ marginTop: 6 }} /> : null}

      {past.data && past.data.length ? <Section title="Past statement imports" /> : null}
      {(past.data ?? []).map((i) => (
        <Card key={i.id}>
          <T bold>
            {APP_NAME[i.app]} · {shortDate(i.imported_at)} · {i.new_count} payments
          </T>
          <T sub size={13}>
            {i.from_time != null && i.to_time != null ? `${shortDate(i.from_time)} to ${shortDate(i.to_time)} · ` : ''}
            {i.already_count} already in Paishe{i.filled_count ? ` · ${i.filled_count} filled in` : ''}
          </T>
          {i.status === 'UNDONE' ? (
            <T sub size={13}>Undone{i.kept_count ? ` (kept ${i.kept_count} you edited)` : ''}</T>
          ) : (
            <Btn title="Undo this import" small danger style={{ marginTop: 8, alignSelf: 'flex-start' }} onPress={() => undo(i)} />
          )}
        </Card>
      ))}
    </Screen>
  );
}

/** What the file holds, before anything is saved. */
function Preview({ r }: { r: StatementOpenResult }) {
  const { c } = useTheme();
  const s = r.summary!;
  const kept = s.earnedPaise + s.refundsPaise - s.spentPaise;
  return (
    <>
      <Ledger style={{ paddingHorizontal: 14, paddingVertical: 6 }}>
        <View style={{ paddingVertical: 8, borderBottomWidth: 2, borderBottomColor: c.text }}>
          <T bold>{APP_NAME[s.app]} statement</T>
          {s.fromTime != null && s.toTime != null ? (
            <T sub size={12.5}>{shortDate(s.fromTime)} to {shortDate(s.toTime)}</T>
          ) : null}
        </View>
        <RuleRow label="Payments found" value={String(s.found)} />
        <RuleRow label="New, will be added" value={String(s.newCount)} strong />
        <RuleRow label="Already in Paishe" value={String(s.alreadyInPaishe)} />
        {s.detailsToFill ? <RuleRow label="Already in Paishe, missing details filled in" value={String(s.detailsToFill)} /> : null}
        <RuleRow label="Possible duplicates (you decide)" value={String(s.possibleDuplicates)} />
        <RuleRow label="Failed, left out" value={String(s.failedLeftOut)} />
        {s.repeatsInFile ? <RuleRow label="Same payment twice in the file" value={String(s.repeatsInFile)} /> : null}
        <RuleRow label="Not understood" value={String(s.notUnderstood)} last />
      </Ledger>
      <Ledger style={{ paddingHorizontal: 14, paddingVertical: 6 }}>
        <T sub size={12} style={{ paddingTop: 6 }}>New payments only</T>
        <RuleRow label="Spent" value={formatMoney(s.spentPaise)} color={c.debit} />
        <RuleRow label="Earned" value={formatMoney(s.earnedPaise)} color={c.credit} />
        <RuleRow label="Refunds" value={formatMoney(s.refundsPaise)} color={c.refund} />
        <RuleRow label="Kept" value={formatMoney(kept)} strong last />
      </Ledger>
      {r.issues && r.issues.length ? (
        <Card>
          <T bold>Not understood</T>
          <T sub size={13} style={{ marginBottom: 6 }}>
            These lines look like payments, but Paishe couldn’t read them for sure. They won’t be added.
          </T>
          {r.issues.slice(0, 50).map((i) => (
            <T key={`${i.page}-${i.line}`} size={13} style={{ marginBottom: 6 }} color={c.danger}>
              Page {i.page}, line {i.line}: {i.reason}
              {'\n'}
              <T size={13} sub>
                {i.text}
              </T>
            </T>
          ))}
        </Card>
      ) : null}
    </>
  );
}

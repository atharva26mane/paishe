import { File } from 'expo-file-system';
import { router, useLocalSearchParams } from 'expo-router';
import React, { useCallback, useEffect, useRef, useState } from 'react';

import { Btn, Card, Field, Screen, Section, T } from '../components/ui';
import { shortDate } from '../lib/dates';
import { formatMoney } from '../lib/money';
import { APP_NAME, openProblem, PaisheStatement, STATEMENT_MIME_TYPES, StatementOpenResult } from '../lib/statement';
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
  const openedOnce = useRef(false);

  const open = useCallback(async (p: string, pw: string | null) => {
    setBusy(true);
    setProblem(null);
    try {
      const r = await PaisheStatement.open(p, pw);
      if (r.status === 'OK') {
        setNeedsPassword(false);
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
    router.back();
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

      {opened?.summary ? <Preview r={opened} /> : null}

      <Btn title="Cancel" onPress={cancel} style={{ marginTop: 6 }} />
    </Screen>
  );
}

function Line({ label, value, strong }: { label: string; value: string | number; strong?: boolean }) {
  return (
    <T size={15} bold={strong} style={{ marginBottom: 4 }}>
      {label}: {value}
    </T>
  );
}

/** What the file holds, before anything is saved. */
function Preview({ r }: { r: StatementOpenResult }) {
  const { c } = useTheme();
  const s = r.summary!;
  const kept = s.earnedPaise + s.refundsPaise - s.spentPaise;
  return (
    <>
      <Section title={`${APP_NAME[s.app]} statement`} />
      <Card>
        <Line label="Payments found" value={s.found} strong />
        {s.fromTime != null && s.toTime != null ? (
          <Line label="Dates" value={`${shortDate(s.fromTime)} to ${shortDate(s.toTime)}`} />
        ) : null}
        <Line label="New, will be added" value={s.newCount} strong />
        <Line label="Already in Paishe" value={s.alreadyInPaishe} />
        {s.detailsToFill ? <Line label="Already in Paishe, missing details filled in" value={s.detailsToFill} /> : null}
        <Line label="Possible duplicates (you decide)" value={s.possibleDuplicates} />
        <Line label="Failed, left out" value={s.failedLeftOut} />
        {s.repeatsInFile ? <Line label="Same payment twice in the file" value={s.repeatsInFile} /> : null}
        <Line label="Not understood" value={s.notUnderstood} />
      </Card>
      <Card>
        <T sub size={13} style={{ marginBottom: 6 }}>
          New payments only
        </T>
        <Line label="Spent" value={formatMoney(s.spentPaise)} />
        <Line label="Earned" value={formatMoney(s.earnedPaise)} />
        <Line label="Refunds" value={formatMoney(s.refundsPaise)} />
        <Line label="Kept" value={formatMoney(kept)} strong />
      </Card>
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

import { File } from 'expo-file-system';
import { router, useLocalSearchParams } from 'expo-router';
import React, { useCallback, useEffect, useRef, useState } from 'react';

import { Btn, Card, Field, Screen, Section, T } from '../components/ui';
import { openProblem, PaisheStatement, STATEMENT_MIME_TYPES, StatementOpenResult } from '../lib/statement';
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
            label="File password"
            value={password}
            onChangeText={setPassword}
            secureTextEntry
            autoCapitalize="none"
            autoCorrect={false}
            autoComplete="off"
            importantForAutofill="no"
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

      {opened ? (
        <Card>
          <T bold>File opened</T>
          <T sub>
            Read {opened.lines ?? 0} lines from this {opened.kind} file.
          </T>
        </Card>
      ) : null}

      <Btn title="Cancel" onPress={cancel} style={{ marginTop: 6 }} />
    </Screen>
  );
}

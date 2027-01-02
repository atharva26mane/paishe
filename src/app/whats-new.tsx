import { router, useFocusEffect } from 'expo-router';
import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { AppState, View } from 'react-native';

import { Btn, Card, Row, Screen, Section, T } from '../components/ui';
import { q1 } from '../lib/db';
import PaisheNative, { CatchUpResult, SetupStatus } from '../lib/native';
import { getStatus, listenerDropped, requestReadSms, requestSms } from '../lib/setup';
import { useTheme } from '../lib/theme';
import { catchUpMessage, catchUpSince, versionLabel } from '../lib/updates';
import { notesFor } from '../lib/whatsNew';

/** One permission: tick or cross, and a button to fix it. */
function Perm({ ok, title, why, problem, action, onPress }: { ok: boolean; title: string; why: string; problem?: string | null; action: string; onPress: () => void }) {
  const { c } = useTheme();
  return (
    <View style={{ paddingVertical: 8, borderBottomWidth: 1, borderBottomColor: c.border }}>
      <Row>
        <T size={18} style={{ marginRight: 8 }}>{ok ? '✅' : '❌'}</T>
        <View style={{ flex: 1 }}>
          <T semi>{title}</T>
          <T sub size={13}>{why}</T>
          {problem ? <T size={13} color={c.danger}>{problem}</T> : null}
        </View>
      </Row>
      {!ok ? <Btn title={action} small onPress={onPress} style={{ marginTop: 6, alignSelf: 'flex-start' }} /> : null}
    </View>
  );
}

/**
 * Shown once after an update: what changed, whether the permissions survived it, and a check for
 * bank SMS that came while Paishe was being replaced (its SMS receiver wasn't there for them).
 */
export default function WhatsNew() {
  const { c } = useTheme();
  const version = useMemo(() => {
    try {
      return PaisheNative.appVersion();
    } catch {
      return null;
    }
  }, []);
  const notes = version ? notesFor(version.versionName) : [];

  const [s, setS] = useState<SetupStatus | null>(null);
  const refresh = useCallback(() => {
    try {
      setS(getStatus());
    } catch {
      setS(null);
    }
  }, []);
  useFocusEffect(refresh);
  useEffect(() => {
    const sub = AppState.addEventListener('change', (st) => st === 'active' && refresh());
    return () => sub.remove();
  }, [refresh]);
  // notification access on, reader not connected yet: look again, so the tick is right soon
  const waiting = !!s && s.notificationAccess && !s.listenerConnected;
  useEffect(() => {
    if (!waiting) return;
    const t = setInterval(refresh, 2000);
    return () => clearInterval(t);
  }, [waiting, refresh]);

  const [running, setRunning] = useState(false);
  const [result, setResult] = useState<CatchUpResult | null>(null);
  const [error, setError] = useState<string | null>(null);

  const runCheck = useCallback(async () => {
    setRunning(true);
    setError(null);
    setResult(null);
    try {
      const v = PaisheNative.appVersion();
      // the newest SMS the live receiver handled
      const last = await q1<{ t: number | null }>("SELECT MAX(received_at) AS t FROM evidence WHERE source='SMS' AND import_id IS NULL");
      const since = catchUpSince({ now: Date.now(), lastUpdateTime: v.lastUpdateTime, lastSmsAt: last?.t ?? null });
      setResult(await PaisheNative.catchUpScan(since));
    } catch (e) {
      setError(`Could not check missed SMS: ${String(e instanceof Error ? e.message : e)}`);
    } finally {
      setRunning(false);
    }
  }, []);

  // once, when the screen opens
  const started = useRef(false);
  useEffect(() => {
    if (started.current) return;
    started.current = true;
    runCheck();
  }, [runCheck]);

  function done() {
    if (router.canGoBack()) router.back();
    else router.replace('/');
  }

  const found = result?.status === 'done' && result.added + result.unclear > 0;

  return (
    <Screen>
      <T bold size={18}>{version ? versionLabel(version) : 'Paishe'}</T>
      {notes.length ? (
        <Card style={{ marginTop: 8 }}>
          {notes.map((line) => (
            <T key={line} size={14} style={{ marginBottom: 4 }}>
              • {line}
            </T>
          ))}
        </Card>
      ) : null}

      <Section title="SMS that came during the update" />
      <Card>
        {running ? <T>Checking bank SMS that came while Paishe was being updated…</T> : null}
        {result ? (
          <T semi color={result.status === 'done' ? c.text : c.danger}>
            {catchUpMessage(result)}
          </T>
        ) : null}
        {error ? <T color={c.danger}>{error}</T> : null}
        {result?.status === 'done' ? (
          <T sub size={13} style={{ marginTop: 4 }}>
            Added ones are saved like Scan old messages saves them: no popup, and Undo is there in Past imports.
          </T>
        ) : null}
        <Row style={{ marginTop: 8, flexWrap: 'wrap', gap: 8 }}>
          {!running ? <Btn title="Check again" small onPress={runCheck} /> : null}
          {found ? <Btn title="Open Transactions" small onPress={() => router.push('/transactions')} /> : null}
          {result?.status === 'scanOpen' || found ? <Btn title="Scan old messages" small onPress={() => router.push('/history-scan')} /> : null}
        </Row>
      </Card>

      <Section title="Permissions after the update" />
      <Card style={{ paddingVertical: 4 }}>
        {!s ? (
          <T sub>Could not read the permissions.</T>
        ) : (
          <>
            <Perm ok={s.sms} title="SMS" why="Reads bank SMS when money goes out or comes in." action="Allow SMS" onPress={() => requestSms().then(refresh)} />
            <Perm
              ok={s.readSms}
              title="Read old SMS"
              why="Needed for the check above and for Scan old messages."
              action="Allow reading SMS"
              onPress={async () => {
                const ok = await requestReadSms();
                refresh();
                if (ok && result?.status === 'noPermission') runCheck();
              }}
            />
            <Perm
              ok={s.notificationAccess && s.listenerConnected}
              title="Notification access"
              why="Reads GPay / PhonePe / WhatsApp payment alerts."
              problem={
                listenerDropped(s)
                  ? 'The switch is on, but Android has disconnected Paishe. Turn it off and on again.'
                  : waiting
                    ? 'The switch is on. Waiting for Android to connect…'
                    : null
              }
              action="Open notification access"
              onPress={() => PaisheNative.openSettings('notificationAccess')}
            />
            <Perm
              ok={s.overlay}
              title="Display over other apps"
              why="So the payment popup can appear over any app."
              action="Open display over apps"
              onPress={() => PaisheNative.openSettings('overlay')}
            />
          </>
        )}
      </Card>
      <Btn title="Done" primary onPress={done} style={{ marginTop: 6 }} />
    </Screen>
  );
}

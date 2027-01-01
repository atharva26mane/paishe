import { useFocusEffect } from 'expo-router';
import React, { useCallback, useEffect, useState } from 'react';
import { AppState, View } from 'react-native';

import { Btn, Card, Row, Screen, Section, T } from '../components/ui';
import { getSetting, setSetting } from '../lib/db';
import PaisheNative, { SetupStatus } from '../lib/native';
import { getStatus, listenerDropped, requestPostNotifications, requestReadSms, requestSms } from '../lib/setup';
import { useTheme } from '../lib/theme';

function Item({
  n,
  ok,
  title,
  problem,
  why,
  action,
  onPress,
}: {
  n: number;
  ok: boolean;
  title: string;
  /** What is wrong although the switch is on. */
  problem?: string | null;
  why: string;
  action: string;
  onPress: () => void;
}) {
  const { c } = useTheme();
  return (
    <Card>
      <Row>
        <T size={22} style={{ marginRight: 8 }}>{ok ? '✅' : '❌'}</T>
        <View style={{ flex: 1 }}>
          <T bold>
            {n}. {title}
          </T>
          <T sub size={13}>
            {why}
          </T>
          {problem ? (
            <T size={13} color={c.danger} style={{ marginTop: 4 }}>
              {problem}
            </T>
          ) : null}
        </View>
      </Row>
      {!ok ? <Btn title={action} onPress={onPress} small style={{ marginTop: 8, alignSelf: 'flex-start' }} /> : null}
      {ok ? <T size={13} color={c.credit} style={{ marginTop: 4 }}>Done</T> : null}
    </Card>
  );
}

export default function SetupScreen() {
  const { c } = useTheme();
  const [s, setS] = useState<SetupStatus | null>(null);
  const [samsungDone, setSamsungDone] = useState(false);

  const refresh = useCallback(() => {
    try {
      setS(getStatus());
    } catch {
      setS(null);
    }
    getSetting('samsung_done').then((v) => setSamsungDone(v === '1'));
  }, []);

  useFocusEffect(refresh);
  useEffect(() => {
    const sub = AppState.addEventListener('change', (st) => st === 'active' && refresh());
    return () => sub.remove();
  }, [refresh]);

  // access on, but the reader isn't connected (yet): keep looking, so the tick is never wrong for long
  const waiting = !!s && s.notificationAccess && !s.listenerConnected;
  useEffect(() => {
    if (!waiting) return;
    const t = setInterval(refresh, 2000);
    return () => clearInterval(t);
  }, [waiting, refresh]);

  if (!s) return <Screen><T>Loading…</T></Screen>;
  const samsung = s.manufacturer.toLowerCase().includes('samsung');

  return (
    <Screen>
      <Card style={{ backgroundColor: c.warnBg, borderColor: c.warnBg }}>
        <T bold color={c.warnText}>First: allow restricted settings</T>
        <T color={c.warnText} size={14} style={{ marginTop: 4 }}>
          Android blocks SMS and notification access for apps installed from an APK. If a switch below is greyed out
          or says &quot;Restricted setting&quot;:
        </T>
        <T color={c.warnText} size={14} style={{ marginTop: 6 }}>
          1. Tap the button below to open Paishe&apos;s App info.{'\n'}2. Tap ⋮ (top right corner).{'\n'}3. Tap
          &quot;Allow restricted settings&quot; and confirm.{'\n'}4. Come back here and finish the list.
        </T>
        <T color={c.warnText} size={13} style={{ marginTop: 6 }}>
          If you don&apos;t see the ⋮ option yet, first try turning on SMS (row 1) once, then come back to App info.
        </T>
        <Btn title="Open Paishe App info" onPress={() => PaisheNative.openSettings('appInfo')} small style={{ marginTop: 8, alignSelf: 'flex-start' }} />
      </Card>

      <Card>
        <T bold>If Play Protect blocked the install</T>
        <T size={14} style={{ marginTop: 4 }}>
          Google blocks apps that read SMS or notifications when they are installed from a browser or file manager.
          Paishe needs both, so every new APK can hit this. Two ways to install:
        </T>
        <T size={14} style={{ marginTop: 6 }}>
          1. From a laptop with a USB cable: adb install -r paishe.apk (keeps your data).{'\n'}2. On the phone: Play Store →
          your profile → Play Protect → ⚙ → turn off &quot;Scan apps with Play Protect&quot;, install the APK, then turn
          it back on.
        </T>
      </Card>

      <Item n={1} ok={s.sms} title="SMS permission" why="To read bank SMS when money goes out or comes in." action="Allow SMS" onPress={() => requestSms().then(refresh)} />
      <Item
        n={2}
        ok={s.notificationAccess && s.listenerConnected}
        problem={
          listenerDropped(s)
            ? 'The switch is on, but Android has disconnected Paishe, so app alerts are not being read. Turn the switch off and on again. If that does not help, restart the phone.'
            : waiting
              ? 'The switch is on. Waiting for Android to connect…'
              : null
        }
        title="Notification access"
        why="To read GPay / PhonePe / WhatsApp payment alerts. Turn Paishe ON in the list."
        action="Open notification access"
        onPress={() => PaisheNative.openSettings('notificationAccess')}
      />
      <Item
        n={3}
        ok={s.overlay}
        title="Display over other apps"
        why="So the payment popup can appear over any app."
        action="Open display over apps"
        onPress={() => PaisheNative.openSettings('overlay')}
      />
      <Item
        n={4}
        ok={s.postNotifications}
        title="Notifications"
        why="A notification for each payment, in case you miss the popup, and reminders."
        action="Allow notifications"
        onPress={() => requestPostNotifications().then(refresh)}
      />
      <Item
        n={5}
        ok={s.battery}
        title="Ignore battery optimization"
        why="So the phone doesn't stop Paishe in the background."
        action="Allow (choose Allow / Unrestricted)"
        onPress={() => PaisheNative.openSettings('battery')}
      />

      <Item
        n={6}
        ok={s.readSms}
        title="Read old SMS (optional)"
        why="Only for Scan old messages: reads your inbox once, offline. Live detection works without it."
        action="Allow reading SMS"
        onPress={() => requestReadSms().then(refresh)}
      />
      <Section title={samsung ? 'Samsung phone: do this once' : 'Samsung phones only'} />
      <Card>
        <T bold>Keep Paishe awake</T>
        <T size={14} style={{ marginTop: 4 }}>
          1. Settings → Battery → Background usage limits → Never sleeping apps → add Paishe.{'\n'}2. In the same
          screen, make sure Paishe is not in &quot;Sleeping apps&quot; or &quot;Deep sleeping apps&quot;, and turn off
          &quot;Put unused apps to sleep&quot; for it.{'\n'}3. Paishe App info → Battery → Unrestricted.
        </T>
        <Row style={{ marginTop: 8, flexWrap: 'wrap', gap: 8 }}>
          <Btn title="Open battery settings" small onPress={() => PaisheNative.openSettings('samsungBattery')} />
          <Btn title="Open App info" small onPress={() => PaisheNative.openSettings('appInfo')} />
        </Row>
        <Row style={{ marginTop: 10 }}>
          <T size={22} style={{ marginRight: 8 }}>{samsungDone ? '✅' : '⬜'}</T>
          <Btn
            title={samsungDone ? 'Marked as done' : 'I did these steps'}
            small
            primary={!samsungDone}
            onPress={() => {
              const v = !samsungDone;
              setSamsungDone(v);
              setSetting('samsung_done', v ? '1' : '0');
            }}
          />
        </Row>
      </Card>
      <T sub size={12} style={{ marginTop: 6 }}>
        Android {s.sdkInt} · {s.manufacturer}
      </T>
    </Screen>
  );
}

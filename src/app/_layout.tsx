import { router, Stack, useRootNavigationState } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import React, { useEffect, useRef } from 'react';
import { KeyboardAvoidingView } from 'react-native';

import { LockGate } from '../components/LockGate';
import PaisheNative from '../lib/native';
import { PaisheStatement } from '../lib/statement';
import { Fonts, ThemeProvider, useTheme } from '../lib/theme';
import { shouldShowWhatsNew } from '../lib/updates';

/**
 * A notification opens its screen directly. Keep Home underneath it, so there is a back arrow and
 * "Save changes" has somewhere to return to.
 */
export const unstable_settings = { anchor: '(tabs)' };

/** Android Share → Paishe: open the statement import screen with the shared file. */
function useSharedStatement() {
  const ready = !!useRootNavigationState()?.key;
  useEffect(() => {
    if (!ready) return;
    const openShared = () => {
      const s = PaisheStatement.takeShared();
      if (!s) return;
      router.push({ pathname: '/statement-import', params: { ...(s.path ? { path: s.path } : {}), ...(s.error ? { error: s.error } : {}) } });
    };
    // Listen first, then look: the copy runs in the background and may finish in between.
    const sub = PaisheStatement.addListener('onStatementShared', openShared);
    openShared();
    return () => sub.remove();
  }, [ready]);
}

/**
 * First start after an update: "What's new" once (also checks permissions and SMS missed meanwhile).
 * Not on a fresh install. The version that ran is stored at once, so it is shown only once.
 */
function useWhatsNewOnce() {
  const ready = !!useRootNavigationState()?.key;
  const checked = useRef(false);
  useEffect(() => {
    if (!ready || checked.current) return;
    checked.current = true;
    try {
      const v = PaisheNative.appVersion();
      const stored = PaisheNative.lastRunVersionCode();
      const show = shouldShowWhatsNew({ stored, current: v.versionCode, firstInstallTime: v.firstInstallTime, lastUpdateTime: v.lastUpdateTime });
      if (stored !== v.versionCode) PaisheNative.setLastRunVersionCode(v.versionCode);
      if (show) router.push('/whats-new');
    } catch {}
  }, [ready]);
}

function AppStack() {
  const { c, dark } = useTheme();
  useSharedStatement();
  useWhatsNewOnce();
  return (
    <>
      <StatusBar style={dark ? 'light' : 'dark'} />
      {/* Android draws the keyboard over the app without resizing it, so make room for it here:
          otherwise the box being typed in, and the Save button below it, stay hidden. */}
      <KeyboardAvoidingView behavior="padding" style={{ flex: 1, backgroundColor: c.bg }}>
        <Stack
          screenOptions={{
            headerStyle: { backgroundColor: c.card },
            headerTintColor: c.text,
            headerTitleStyle: { fontFamily: Fonts.bold, fontWeight: '400' },
            contentStyle: { backgroundColor: c.bg },
          }}>
          <Stack.Screen name="(tabs)" options={{ headerShown: false }} />
          <Stack.Screen name="setup" options={{ title: 'Setup checklist' }} />
          <Stack.Screen name="test-tools" options={{ title: 'Test tools' }} />
          <Stack.Screen name="review" options={{ title: 'Needs review' }} />
          <Stack.Screen name="alert-log" options={{ title: 'Alert log' }} />
          <Stack.Screen name="pending" options={{ title: 'Pending' }} />
          <Stack.Screen name="tx/[id]" options={{ title: 'Payment entry' }} />
          <Stack.Screen name="watched-apps" options={{ title: 'Watched apps' }} />
          <Stack.Screen name="unrecognized" options={{ title: 'Unrecognized' }} />
          <Stack.Screen name="own-names" options={{ title: 'My own names' }} />
          <Stack.Screen name="tx/new" options={{ title: 'New cash entry' }} />
          <Stack.Screen name="categories" options={{ title: 'Categories & sources' }} />
          <Stack.Screen name="owed" options={{ title: 'Money owed' }} />
          <Stack.Screen name="ai-copy" options={{ title: 'Copy for AI' }} />
          <Stack.Screen name="ai-paste" options={{ title: 'Paste AI reply' }} />
          <Stack.Screen name="report/[id]" options={{ title: 'AI report' }} />
          <Stack.Screen name="backup" options={{ title: 'Backup' }} />
          <Stack.Screen name="history-scan" options={{ title: 'Scan old messages' }} />
          <Stack.Screen name="insights" options={{ title: 'Insights' }} />
          <Stack.Screen name="insights-list" options={{ title: 'Payments' }} />
          <Stack.Screen name="name-categories" options={{ title: 'Category once per name' }} />
          <Stack.Screen name="name-joins" options={{ title: 'Join names' }} />
          <Stack.Screen name="statement-import" options={{ title: 'Import statement' }} />
          <Stack.Screen name="whats-new" options={{ title: "What's new" }} />
        </Stack>
      </KeyboardAvoidingView>
    </>
  );
}

export default function RootLayout() {
  return (
    <ThemeProvider>
      <LockGate>
        <AppStack />
      </LockGate>
    </ThemeProvider>
  );
}

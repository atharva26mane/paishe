import { Stack } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import React from 'react';

import { LockGate } from '../components/LockGate';
import { ThemeProvider, useTheme } from '../lib/theme';

function AppStack() {
  const { c, dark } = useTheme();
  return (
    <>
      <StatusBar style={dark ? 'light' : 'dark'} />
      <Stack
        screenOptions={{
          headerStyle: { backgroundColor: c.card },
          headerTintColor: c.text,
          contentStyle: { backgroundColor: c.bg },
        }}>
        <Stack.Screen name="(tabs)" options={{ headerShown: false }} />
        <Stack.Screen name="setup" options={{ title: 'Setup checklist' }} />
        <Stack.Screen name="test-tools" options={{ title: 'Test tools' }} />
        <Stack.Screen name="pending" options={{ title: 'Pending' }} />
        <Stack.Screen name="tx/[id]" options={{ title: 'Edit payment' }} />
        <Stack.Screen name="watched-apps" options={{ title: 'Watched apps' }} />
        <Stack.Screen name="unrecognized" options={{ title: 'Unrecognized' }} />
        <Stack.Screen name="own-names" options={{ title: 'My own names' }} />
        <Stack.Screen name="tx/new" options={{ title: 'Add payment' }} />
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
      </Stack>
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

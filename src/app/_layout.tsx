import { Stack } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import React from 'react';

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
        <Stack.Screen name="tx/[id]" options={{ title: 'Payment' }} />
      </Stack>
    </>
  );
}

export default function RootLayout() {
  return (
    <ThemeProvider>
      <AppStack />
    </ThemeProvider>
  );
}

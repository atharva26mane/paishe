import * as LocalAuthentication from 'expo-local-authentication';
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { AppState, StyleSheet, View } from 'react-native';

import { getSetting } from '../lib/db';
import { useTheme } from '../lib/theme';
import { Btn, T } from './ui';

const RELOCK_AFTER_MS = 60_000;

export async function authenticate(prompt = 'Unlock Paishe'): Promise<boolean> {
  try {
    const r = await LocalAuthentication.authenticateAsync({
      promptMessage: prompt,
      disableDeviceFallback: false, // fingerprint, or phone PIN / pattern
      cancelLabel: 'Cancel',
    });
    return r.success;
  } catch {
    return false;
  }
}

/**
 * Fingerprint lock: on app open, and when coming back after 1 minute in the background.
 * (The payment popup over other apps never needs unlocking, so it stays fast.)
 */
export function LockGate({ children }: { children: React.ReactNode }) {
  const { c } = useTheme();
  const [checked, setChecked] = useState(false);
  const [locked, setLocked] = useState(false);
  const leftAt = useRef<number | null>(null);
  const prompting = useRef(false);

  const unlock = useCallback(async () => {
    if (prompting.current) return;
    prompting.current = true;
    const ok = await authenticate();
    prompting.current = false;
    if (ok) setLocked(false);
  }, []);

  useEffect(() => {
    getSetting('lock_enabled')
      .then((v) => {
        const on = v === '1';
        setLocked(on);
        setChecked(true);
        if (on) unlock();
      })
      .catch(() => setChecked(true));
  }, [unlock]);

  useEffect(() => {
    const sub = AppState.addEventListener('change', async (s) => {
      if (s === 'background') leftAt.current = Date.now();
      if (s === 'active' && leftAt.current != null) {
        const away = Date.now() - leftAt.current;
        leftAt.current = null;
        if (away >= RELOCK_AFTER_MS && (await getSetting('lock_enabled')) === '1') {
          setLocked(true);
          unlock();
        }
      }
    });
    return () => sub.remove();
  }, [unlock]);

  // The screens stay mounted under the lock cover, so you come back to where you were.
  return (
    <View style={{ flex: 1 }}>
      {children}
      {!checked || locked ? (
        <View
          style={[StyleSheet.absoluteFill, { backgroundColor: c.bg, alignItems: 'center', justifyContent: 'center', padding: 24 }]}>
          {checked ? (
            <>
              <T bold size={22}>Paishe is locked</T>
              <T sub style={{ marginTop: 6, marginBottom: 16, textAlign: 'center' }}>Use your fingerprint or phone PIN to open.</T>
              <Btn title="Unlock" primary onPress={unlock} />
            </>
          ) : null}
        </View>
      ) : null}
    </View>
  );
}

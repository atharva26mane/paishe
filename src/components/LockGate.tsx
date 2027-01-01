import * as LocalAuthentication from 'expo-local-authentication';
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, AppState, StyleSheet, View } from 'react-native';

import { getSetting, setSetting } from '../lib/db';
import PaisheNative from '../lib/native';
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

/** If the setting can't be read, stay locked: better one fingerprint too many than open by mistake. */
async function lockIsOn(): Promise<boolean> {
  try {
    return (await getSetting('lock_enabled')) === '1';
  } catch {
    return true;
  }
}

/** True when the phone itself has no fingerprint, PIN or pattern any more, so nothing could ever unlock Paishe. */
async function phoneHasNoLock(): Promise<boolean> {
  try {
    return (await LocalAuthentication.getEnrolledLevelAsync()) === LocalAuthentication.SecurityLevel.NONE;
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
  const [noPhoneLock, setNoPhoneLock] = useState(false);
  const leftAt = useRef<number | null>(null);
  const prompting = useRef(false);

  const unlock = useCallback(async () => {
    if (prompting.current) return;
    prompting.current = true;
    try {
      const none = await phoneHasNoLock();
      setNoPhoneLock(none);
      if (!none && (await authenticate())) setLocked(false);
    } finally {
      prompting.current = false;
    }
  }, []);

  /** Only offered when the phone has no screen lock left: whoever removed it had to know the phone's PIN. */
  const openWithoutLock = useCallback(async () => {
    if (!(await phoneHasNoLock())) return unlock(); // he has set one meanwhile
    try {
      await setSetting('lock_enabled', '0');
      await PaisheNative.hideInRecents(false);
      setNoPhoneLock(false);
      setLocked(false);
    } catch (e) {
      Alert.alert('Could not turn the lock off', String(e));
    }
  }, [unlock]);

  useEffect(() => {
    lockIsOn().then((on) => {
      setLocked(on);
      setChecked(true);
      // the recent-apps list shows a picture of the last screen: not while the lock is on
      PaisheNative.hideInRecents(on).catch(() => {});
      if (on) unlock();
    });
  }, [unlock]);

  useEffect(() => {
    const sub = AppState.addEventListener('change', async (s) => {
      if (s === 'background') leftAt.current = Date.now();
      if (s === 'active' && leftAt.current != null) {
        const away = Date.now() - leftAt.current;
        leftAt.current = null;
        if (away >= RELOCK_AFTER_MS && (await lockIsOn())) {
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
              {noPhoneLock ? (
                <>
                  <T sub style={{ marginTop: 6, marginBottom: 16, textAlign: 'center' }}>
                    This phone has no fingerprint, PIN or pattern any more, so there is nothing to unlock Paishe with. Set one in
                    phone settings, or turn Paishe&apos;s lock off.
                  </T>
                  <Btn title="Open phone settings" primary onPress={() => PaisheNative.openSettings('security')} />
                  <Btn title="I have set one, unlock" onPress={unlock} style={{ marginTop: 8 }} />
                  <Btn title="Turn Paishe's lock off" onPress={openWithoutLock} style={{ marginTop: 8 }} />
                </>
              ) : (
                <>
                  <T sub style={{ marginTop: 6, marginBottom: 16, textAlign: 'center' }}>Use your fingerprint or phone PIN to open.</T>
                  <Btn title="Unlock" primary onPress={unlock} />
                </>
              )}
            </>
          ) : null}
        </View>
      ) : null}
    </View>
  );
}

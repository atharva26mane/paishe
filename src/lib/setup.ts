import { PermissionsAndroid, Platform } from 'react-native';

import PaisheNative, { SetupStatus } from './native';

export function getStatus(): SetupStatus {
  return PaisheNative.getStatus();
}

export function missingCount(s: SetupStatus): number {
  return [s.sms, s.notificationAccess, s.overlay, s.postNotifications, s.battery].filter((x) => !x).length;
}

const startedAt = Date.now();
/** Android connects the notification reader a moment after the app starts. */
export const LISTENER_WAIT_MS = 15_000;

/** Access is on, but Android has dropped the reader: GPay / PhonePe alerts are not coming in. */
export function listenerDropped(s: Pick<SetupStatus, 'notificationAccess' | 'listenerConnected'>, sinceStartMs = Date.now() - startedAt): boolean {
  return s.notificationAccess && !s.listenerConnected && sinceStartMs >= LISTENER_WAIT_MS;
}

/** Ask for SMS permission. Blocked by "restricted settings" on sideloaded apps -> opens App info. */
export async function requestSms(): Promise<void> {
  if (Platform.OS !== 'android') return;
  const r = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.RECEIVE_SMS);
  if (r !== PermissionsAndroid.RESULTS.GRANTED) await PaisheNative.openSettings('appInfo');
}

export async function requestPostNotifications(): Promise<void> {
  if (Platform.OS !== 'android') return;
  if (Number(Platform.Version) < 33) return;
  const r = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS);
  if (r !== PermissionsAndroid.RESULTS.GRANTED) await PaisheNative.openSettings('notifications');
}

/** "Read SMS" for the one-time scan of old messages. Returns true if allowed. */
export async function requestReadSms(): Promise<boolean> {
  if (Platform.OS !== 'android') return false;
  const r = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.READ_SMS);
  if (r === PermissionsAndroid.RESULTS.GRANTED) return true;
  await PaisheNative.openSettings('appInfo');
  return false;
}

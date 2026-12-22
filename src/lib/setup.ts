import { PermissionsAndroid, Platform } from 'react-native';

import PaisheNative, { SetupStatus } from './native';

export function getStatus(): SetupStatus {
  return PaisheNative.getStatus();
}

export function missingCount(s: SetupStatus): number {
  return [s.sms, s.notificationAccess, s.overlay, s.postNotifications, s.battery].filter((x) => !x).length;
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

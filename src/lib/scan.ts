import { Alert } from 'react-native';

import { setSetting } from './db';
import PaisheNative from './native';
import { getStatus, requestReadSms } from './setup';

export type ImportRow = {
  id: number;
  status: 'SCANNING' | 'READY' | 'IMPORTED' | 'CANCELLED' | 'UNDONE';
  started_at: number;
  imported_at: number | null;
  undone_at: number | null;
  total_estimate: number;
  checked: number;
  new_count: number;
  already_count: number;
  unrec_count: number;
  kept_count: number;
  error: string | null;
};

/** Start a scan (asks for "read SMS" first). Used by this screen and the one-time offer on Home. */
export async function startScan(): Promise<boolean> {
  await setSetting('history_offer', 'done');
  let ok = false;
  try {
    ok = getStatus().readSms;
  } catch {}
  if (!ok) ok = await requestReadSms();
  if (!ok) {
    Alert.alert('Paishe needs "read SMS"', 'Allow SMS for Paishe in App info → Permissions, then try again.');
    return false;
  }
  await PaisheNative.scanStart();
  return true;
}


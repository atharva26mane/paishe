export type DataChangedEvent = { what: string };

export type PaisheNativeModuleEvents = {
  onDataChanged: (params: DataChangedEvent) => void;
};

export type Row = Record<string, string | number | null>;

export type RunResult = { lastId: number | null; changes: number };

export type SetupStatus = {
  sms: boolean;
  readSms: boolean;
  notificationAccess: boolean;
  /** False when Android has dropped the notification reader, even with access on. */
  listenerConnected: boolean;
  overlay: boolean;
  postNotifications: boolean;
  battery: boolean;
  sdkInt: number;
  manufacturer: string;
  packageName: string;
};

export type SimulateResult = { kind: string; txId: number | null; message: string };

export type LaunchableApp = { packageName: string; label: string };

export type ScanPreview = {
  importId: number;
  checked: number;
  found: number;
  newCount: number;
  already: number;
  notUnderstood: number;
  personal: number;
  from: number | null;
  to: number | null;
  spent: number;
  earned: number;
  refunds: number;
  leftOut: number;
  /** Of the new ones: might already be saved, will wait in Needs review. */
  toReview: number;
};

export type ImportResult = { imported: number; already: number; unrecognized: number; backupPath: string | null };

export type UndoResult = { removed: number; kept: number; unrecognizedRemoved: number };

export type JoinName = { key: string; name: string; count: number };

/** Answer to "Same payment?". 'conflict' = both have these details and they differ: ask which to keep. */
export type PairResult =
  | { result: 'joined'; joinId: number; keepId: number }
  | { result: 'conflict'; fields: string[] }
  | { result: 'different' }
  | { result: 'gone' };

export type BusyReason = 'popup' | 'scan' | 'import' | 'restore';

export type UpdateBusy = { busy: boolean; reason: BusyReason | null };

export type AppVersion = { versionName: string; versionCode: number; firstInstallTime: number; lastUpdateTime: number };

/**
 * The check for SMS missed during an update. 'scanOpen': an old-messages scan is open, left alone.
 * 'stopped': it was cancelled meanwhile. 'noPermission': Paishe may not read SMS.
 */
export type CatchUpResult = {
  status: 'done' | 'scanOpen' | 'stopped' | 'noPermission';
  added: number;
  already: number;
  unclear: number;
  checked: number;
};

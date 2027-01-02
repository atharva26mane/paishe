import { NativeModule, requireNativeModule } from 'expo';

import {
  AppVersion,
  CatchUpResult,
  ImportResult,
  JoinName,
  LaunchableApp,
  PairResult,
  PaisheNativeModuleEvents,
  Row,
  RunResult,
  ScanPreview,
  SetupStatus,
  SimulateResult,
  UndoResult,
  UpdateBusy,
} from './PaisheNative.types';

declare class PaisheNativeModule extends NativeModule<PaisheNativeModuleEvents> {
  dbQuery(sql: string, args: unknown[]): Promise<Row[]>;
  dbRun(sql: string, args: unknown[]): Promise<RunResult>;
  dbBatch(statements: { sql: string; args: unknown[] }[]): Promise<boolean>;
  /** Several reads at one moment in time. */
  dbSnapshot(queries: string[]): Promise<Row[][]>;
  /** Replaces everything with a backup of that schema version. Makes a safety copy first; throws if anything is wrong. */
  restoreBackup(version: number, statements: { sql: string; args: unknown[] }[]): Promise<boolean>;
  /** When the last restore was done, while it can still be undone. */
  lastRestoreAt(): number | null;
  undoRestore(): Promise<boolean>;
  dbPath(): string;
  schemaVersion(): number;
  saveAnswer(id: number, json: string): Promise<boolean>;
  createManual(json: string): Promise<number>;
  /** A missing name typed in Needs review. False if the payment was deleted. */
  setName(id: number, name: string): Promise<boolean>;
  deleteTx(id: number): Promise<boolean>;
  convertUnrecognized(id: number, type: 'DEBIT' | 'CREDIT' | 'REFUND', amountPaise: number, merchant: string | null): Promise<number>;
  settle(direction: 'THEY_OWE' | 'I_OWE', friend: string, amountPaise: number): Promise<number>;
  // Needs review
  /** keepId only after a 'conflict' answer: whose details to keep. */
  decidePair(a: number, b: number, same: boolean, keepId: number | null): Promise<PairResult>;
  undoJoin(joinId: number): Promise<boolean>;
  /** "These are two payments": the alert gets a payment of its own again. Null if it is the only alert. */
  separate(evidenceId: number): Promise<number | null>;
  /** keep = it is a real payment; otherwise it is deleted. */
  resolveFlag(txId: number, kind: string, keep: boolean): Promise<boolean>;
  /** The alert log as text, with names, account digits and ref numbers hidden. */
  exportAlertLog(): Promise<string>;
  /** Call after anything in JS that changed payments: totals, notifications and reminders follow. */
  refresh(): Promise<boolean>;
  simulate(text: string, kind: 'SMS' | 'NOTIFICATION', sender: string, skipRepeatCheck: boolean): Promise<SimulateResult>;
  showPopup(id: number): Promise<boolean>;
  rescheduleReminders(): Promise<boolean>;
  /** Clipboard text that Android's preview and keyboards shouldn't show. */
  copySensitive(text: string): Promise<boolean>;
  /** Hides the app's picture in the recent-apps list. */
  hideInRecents(hide: boolean): Promise<boolean>;
  getStatus(): SetupStatus;
  openSettings(which: string): Promise<boolean>;
  listLaunchableApps(): Promise<LaunchableApp[]>;
  // SMS history scan (old messages never show popups, notifications or reminders)
  scanStart(): Promise<number>;
  scanResume(): Promise<boolean>;
  scanCancel(importId: number): Promise<boolean>;
  scanPreview(importId: number): Promise<ScanPreview>;
  scanImport(importId: number): Promise<ImportResult>;
  scanUndo(importId: number): Promise<UndoResult>;
  nameRule(nameKey: string, kind: 'CATEGORY' | 'SOURCE', categoryId: number | null, skip: boolean): Promise<number>;
  joinSuggestions(): Promise<JoinName[][]>;
  joinNames(keys: string[], mainKey: string, groupName: string): Promise<boolean>;
  unjoinNames(groupKey: string): Promise<boolean>;
  dismissJoin(keys: string[]): Promise<boolean>;
  // Updates (Paishe itself never goes online: the separate Paishe Updater app does)
  /** Is Paishe in the middle of the popup, an SMS scan, a statement import or a restore? */
  updateBusy(): UpdateBusy;
  /** The installed version, as Android reports it. */
  appVersion(): AppVersion;
  isUpdaterInstalled(): boolean;
  /** Opens Paishe Updater; without it the latest release page in the browser. */
  openUpdater(): Promise<'updater' | 'browser' | 'none'>;
  /** The versionCode that ran last time; null on a fresh install or after 0.9.1 and older. */
  lastRunVersionCode(): number | null;
  setLastRunVersionCode(code: number): boolean;
  /** After an update: SMS from `since` on, through the normal scan + import. */
  catchUpScan(since: number): Promise<CatchUpResult>;
  fixFormat(formatKey: string, action: 'TX' | 'IGNORE', type: 'DEBIT' | 'CREDIT' | 'REFUND' | null, amountIndex: number | null): Promise<number>;
}

export default requireNativeModule<PaisheNativeModule>('PaisheNative');

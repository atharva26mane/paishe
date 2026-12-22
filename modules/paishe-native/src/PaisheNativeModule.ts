import { NativeModule, requireNativeModule } from 'expo';

import {
  ImportResult,
  JoinName,
  LaunchableApp,
  PaisheNativeModuleEvents,
  Row,
  RunResult,
  ScanPreview,
  SetupStatus,
  SimulateResult,
  UndoResult,
} from './PaisheNative.types';

declare class PaisheNativeModule extends NativeModule<PaisheNativeModuleEvents> {
  dbQuery(sql: string, args: unknown[]): Promise<Row[]>;
  dbRun(sql: string, args: unknown[]): Promise<RunResult>;
  dbBatch(statements: { sql: string; args: unknown[] }[]): Promise<boolean>;
  dbPath(): string;
  schemaVersion(): number;
  saveAnswer(id: number, json: string): Promise<boolean>;
  createManual(json: string): Promise<number>;
  deleteTx(id: number): Promise<boolean>;
  convertUnrecognized(id: number, type: 'DEBIT' | 'CREDIT' | 'REFUND', amountPaise: number, merchant: string | null): Promise<number>;
  settle(direction: 'THEY_OWE' | 'I_OWE', friend: string, amountPaise: number): Promise<number>;
  simulate(text: string, kind: 'SMS' | 'NOTIFICATION', sender: string, skipRepeatCheck: boolean): Promise<SimulateResult>;
  showPopup(id: number): Promise<boolean>;
  rescheduleReminders(): Promise<boolean>;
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
  fixFormat(formatKey: string, action: 'TX' | 'IGNORE', type: 'DEBIT' | 'CREDIT' | 'REFUND' | null, amountIndex: number | null): Promise<number>;
}

export default requireNativeModule<PaisheNativeModule>('PaisheNative');

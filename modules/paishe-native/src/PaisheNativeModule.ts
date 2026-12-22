import { NativeModule, requireNativeModule } from 'expo';

import {
  LaunchableApp,
  PaisheNativeModuleEvents,
  Row,
  RunResult,
  SetupStatus,
  SimulateResult,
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
}

export default requireNativeModule<PaisheNativeModule>('PaisheNative');

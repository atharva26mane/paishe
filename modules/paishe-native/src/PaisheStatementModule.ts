import { NativeModule, requireNativeModule } from 'expo';

export type StatementOpenStatus =
  | 'OK'
  | 'NEEDS_PASSWORD'
  | 'WRONG_PASSWORD'
  | 'LOCKED_OFFICE'
  | 'NO_TEXT'
  | 'TOO_BIG'
  | 'UNKNOWN';

export type StatementOpenResult = { status: StatementOpenStatus; kind?: 'PDF' | 'XLSX' | 'CSV'; lines?: number };

export type SharedStatement = { path: string | null; error: 'TOO_BIG' | 'CANT_OPEN' | null };

type Events = { onStatementShared: () => void };

declare class PaisheStatementModule extends NativeModule<Events> {
  /** A file shared to Paishe (Android Share) that hasn't been opened yet. */
  takeShared(): SharedStatement | null;
  /** Copies a picked file into Paishe's private cache and returns the private path. */
  copyIn(uri: string): Promise<string>;
  /** Opens a statement. The password is used once, in memory, and never saved. */
  open(path: string, password: string | null): Promise<StatementOpenResult>;
  /** Deletes the copied file(s) and forgets what was read. */
  discard(): Promise<boolean>;
}

export default requireNativeModule<PaisheStatementModule>('PaisheStatement');

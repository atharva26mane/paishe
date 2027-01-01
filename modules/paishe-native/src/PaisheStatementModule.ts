import { NativeModule, requireNativeModule } from 'expo';

export type StatementOpenStatus =
  | 'OK'
  | 'NEEDS_PASSWORD'
  | 'WRONG_PASSWORD'
  | 'LOCKED_OFFICE'
  | 'NO_TEXT'
  | 'TOO_BIG'
  | 'NOT_A_STATEMENT'
  | 'UNKNOWN';

export type StatementSummary = {
  app: 'PHONEPE' | 'GPAY';
  found: number;
  fromTime: number | null;
  toTime: number | null;
  newCount: number;
  alreadyInPaishe: number;
  possibleDuplicates: number;
  failedLeftOut: number;
  repeatsInFile: number;
  notUnderstood: number;
  spentPaise: number;
  earnedPaise: number;
  refundsPaise: number;
  detailsToFill: number;
};

export type StatementIssue = { page: number; line: number; text: string; reason: string };

export type StatementPossible = {
  line: number;
  type: 'DEBIT' | 'CREDIT' | 'REFUND';
  amountPaise: number;
  time: number;
  name: string | null;
  matchesTxId: number;
};

export type StatementOpenResult = {
  status: StatementOpenStatus;
  kind?: 'PDF' | 'XLSX' | 'CSV';
  lines?: number;
  summary?: StatementSummary;
  issues?: StatementIssue[];
  possible?: StatementPossible[];
};

export type StatementImportResult = {
  importId: number;
  added: number;
  filled: number;
  already: number;
  /** Of the added ones: might already be saved. Not counted until he answers in Needs review. */
  toReview: number;
  backupPath: string | null;
};

export type SharedStatement = { path: string | null; error: 'TOO_BIG' | 'CANT_OPEN' | null };

type Events = { onStatementShared: () => void };

declare class PaisheStatementModule extends NativeModule<Events> {
  /** A file shared to Paishe (Android Share) that hasn't been opened yet. */
  takeShared(): SharedStatement | null;
  /** Copies a picked file into Paishe's private cache and returns the private path. */
  copyIn(uri: string): Promise<string>;
  /** Opens a statement. The password is used once, in memory, and never saved. */
  open(path: string, password: string | null): Promise<StatementOpenResult>;
  /** Saves what the preview showed. Possible duplicates go to Needs review. */
  importNow(): Promise<StatementImportResult>;
  /** Removes what that import added (keeps payments edited by hand) and puts back details it filled in. */
  undo(importId: number): Promise<{ removed: number; kept: number; restored: number }>;
  /** Deletes the copied file(s) and forgets what was read. */
  discard(): Promise<boolean>;
}

export default requireNativeModule<PaisheStatementModule>('PaisheStatement');

import { StatementOpenStatus } from '../../modules/paishe-native/src/PaisheStatementModule';

export { default as PaisheStatement } from '../../modules/paishe-native/src/PaisheStatementModule';
export type {
  SharedStatement,
  StatementIssue,
  StatementOpenResult,
  StatementOpenStatus,
  StatementPossible,
  StatementImportResult,
  StatementSummary,
} from '../../modules/paishe-native/src/PaisheStatementModule';

/** File types offered in the picker (PhonePe / Google Pay statements). */
export const STATEMENT_MIME_TYPES = [
  'application/pdf',
  'text/csv',
  'text/comma-separated-values',
  'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  'application/vnd.ms-excel',
];

/** What to tell him when a file can't be opened. Plain words, no codes. */
export function openProblem(status: StatementOpenStatus | 'TOO_BIG' | 'CANT_OPEN'): string | null {
  switch (status) {
    case 'OK':
    case 'NEEDS_PASSWORD':
      return null;
    case 'WRONG_PASSWORD':
      return 'That password did not open the file. Try again.';
    case 'LOCKED_OFFICE':
      return 'This is an old or locked Excel file, which Paishe can’t open. Use the PDF, or save the sheet as .xlsx or .csv without a password.';
    case 'NO_TEXT':
      return 'This PDF has no text in it (it looks like a photo or scan), so Paishe can’t read it.';
    case 'NOT_A_STATEMENT':
      return 'Paishe opened this file, but it doesn’t look like a PhonePe or Google Pay statement.';
    case 'TOO_BIG':
      return 'This file is bigger than 25 MB. Download a shorter date range.';
    case 'CANT_OPEN':
      return 'Paishe couldn’t open the shared file. Try Settings → Import statement instead.';
    default:
      return 'This doesn’t look like a PhonePe or Google Pay statement (PDF, Excel or CSV).';
  }
}

export const APP_NAME: Record<'PHONEPE' | 'GPAY', string> = { PHONEPE: 'PhonePe', GPAY: 'Google Pay' };

/** A row of the statement_imports table. */
export type StatementImportRow = {
  id: number;
  app: 'PHONEPE' | 'GPAY';
  status: 'IMPORTED' | 'UNDONE';
  imported_at: number;
  from_time: number | null;
  to_time: number | null;
  found: number;
  new_count: number;
  already_count: number;
  filled_count: number;
  kept_count: number;
};

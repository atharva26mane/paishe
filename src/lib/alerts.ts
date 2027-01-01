import { KNOWN_APPS } from './apps';
import { inParts, marks, q, TxType } from './db';

/** One alert as Paishe kept it (the "evidence" table). Never changed or deleted by joins. */
export type AlertRow = {
  id: number;
  tx_id: number | null;
  source: string;
  sender: string | null;
  raw_text: string | null;
  received_at: number;
  type: TxType | null;
  amount_paise: number | null;
  name: string | null;
  account_last4: string | null;
  upi_ref: string | null;
  decision: string;
  reason: string | null;
  /** What he did with it since. */
  tx_deleted: number | null;
  unclear_status: string | null;
};

const SELECT = `SELECT e.id, e.tx_id, e.source, e.sender, e.raw_text, e.received_at, e.type, e.amount_paise, e.name, e.account_last4, e.upi_ref,
    e.decision, e.reason, t.deleted_at IS NOT NULL AS tx_deleted, u.status AS unclear_status
  FROM evidence e LEFT JOIN transactions t ON t.id=e.tx_id LEFT JOIN unrecognized u ON u.id=e.unrec_id`;

/** The newest [limit] alerts. */
export function alertLog(limit: number) {
  return q<AlertRow>(`${SELECT} ORDER BY e.received_at DESC, e.id DESC LIMIT ?`, [limit]);
}

/** Every alert behind these payments, oldest first. */
export function alertsOf(txIds: number[]): Promise<AlertRow[]> {
  return inParts(txIds, (part) => q<AlertRow>(`${SELECT} WHERE e.tx_id IN (${marks(part)}) ORDER BY e.received_at, e.id`, part));
}

export function sourceLabel(a: { source: string; sender: string | null }): string {
  switch (a.source) {
    case 'SMS':
      return a.sender ? `SMS from ${a.sender}` : 'SMS';
    case 'NOTIFICATION':
      return a.sender ? `${KNOWN_APPS[a.sender] ?? a.sender} alert` : 'App alert';
    case 'STATEMENT':
      return `${a.sender ?? ''} statement`.trim();
    default:
      return 'Typed by you';
  }
}

/** What Paishe did with the alert, in plain words. */
export function decisionLabel(a: Pick<AlertRow, 'decision'> & Partial<Pick<AlertRow, 'tx_deleted' | 'unclear_status'>>): string {
  const label = decided(a.decision, a.unclear_status);
  return a.tx_deleted ? `${label}. You deleted that payment` : label;
}

function decided(decision: string, unclear?: string | null): string {
  switch (decision) {
    case 'NEW':
      return 'Saved as a new payment';
    case 'ASK':
      return 'Saved, and asked you if it is the same payment';
    case 'JOINED':
      return 'Joined to a payment already saved';
    case 'REPEAT':
      return 'The same alert again, not saved twice';
    case 'UNRECOGNIZED':
      return unclear === 'DISMISSED' ? 'Not clear, and you dismissed it' : 'Not clear: waiting in Needs review';
    case 'IGNORED':
      return 'Not a payment, left out';
    case 'NOT_MONEY':
      return 'Not about money, left out';
    case 'LEGACY':
      return 'Saved by an earlier version of Paishe';
    case 'RAW':
      return 'Kept, not read yet';
    case 'ERROR':
      return 'Kept, but could not be read. Paishe tries again';
    default:
      return decision;
  }
}

const IGNORED: Record<string, string> = {
  otp: 'it is an OTP / verification code',
  request: 'someone asks for money, nothing was paid',
  failed: 'the payment failed or was declined',
  future: 'it is due later, not paid yet',
  promo: 'it is an offer or an advert',
  balance: 'it only tells the balance',
  pending: 'the payment is still processing',
  blocked: 'the transaction was blocked',
  mandate: 'it sets up autopay, no money moved',
  limit: 'it is about a limit, not a payment',
  format: 'you said messages like this are not payments',
};

export function reasonLabel(reason: string | null): string | null {
  return reason ? (IGNORED[reason] ?? reason) : null;
}

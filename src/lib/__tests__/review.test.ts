import { AlertRow, decisionLabel, reasonLabel, sourceLabel } from '../alerts';
import { groupPairs, otherPayment, ReviewTx } from '../review';
import { listenerDropped, LISTENER_WAIT_MS } from '../setup';

jest.mock('../native', () => ({ __esModule: true, default: {} }));

const tx = (id: number, at: number) => ({ id, occurred_at: at, alerts: [], splits: [] }) as unknown as ReviewTx;

describe('Same payment?', () => {
  const txs = new Map([tx(1, 1000), tx(2, 9000), tx(3, 10_000), tx(4, 500)].map((x) => [x.id, x] as const));

  it('shows every payment it could be, the closest in time first', () => {
    const q = groupPairs([{ tx_a: 1, tx_b: 3 }, { tx_a: 2, tx_b: 3 }, { tx_a: 1, tx_b: 4 }], txs);
    expect(q.map((x) => [x.newer.id, x.candidates.map((c) => c.id)])).toEqual([[3, [2, 1]], [4, [1]]]);
  });

  it('skips a pair whose payment is gone', () => {
    expect(groupPairs([{ tx_a: 99, tx_b: 3 }, { tx_a: 1, tx_b: 98 }], txs)).toEqual([]);
  });

  it('finds the other payment in a flag', () => {
    expect(otherPayment('Same ref number as payment #12, but the amount or account differs')).toBe(12);
    expect(otherPayment('Money received, from a sender that is not a bank Paishe knows')).toBeNull();
    expect(otherPayment(null)).toBeNull();
  });
});

describe('alert log words', () => {
  it('has plain words for every decision', () => {
    for (const d of ['NEW', 'ASK', 'JOINED', 'REPEAT', 'UNRECOGNIZED', 'IGNORED', 'NOT_MONEY', 'LEGACY', 'RAW', 'ERROR']) {
      expect(decisionLabel({ decision: d })).not.toBe(d);
    }
    expect(decisionLabel({ decision: 'NEW', tx_deleted: 1 })).toContain('deleted');
    expect(decisionLabel({ decision: 'UNRECOGNIZED', unclear_status: 'DISMISSED' })).toContain('dismissed');
  });

  it('names the source and the reason', () => {
    const a = (source: string, sender: string | null) => ({ source, sender }) as AlertRow;
    expect(sourceLabel(a('SMS', 'VM-SBIUPI'))).toBe('SMS from VM-SBIUPI');
    expect(sourceLabel(a('NOTIFICATION', 'com.phonepe.app'))).toBe('PhonePe alert');
    expect(sourceLabel(a('STATEMENT', 'Google Pay'))).toBe('Google Pay statement');
    expect(sourceLabel(a('MANUAL', null))).toBe('Typed by you');
    expect(reasonLabel('otp')).toContain('OTP');
    expect(reasonLabel('same ref number, amount and type')).toBe('same ref number, amount and type');
    expect(reasonLabel(null)).toBeNull();
  });
});

describe('notification reader', () => {
  it('is only called dropped when access is on and Android had time to connect it', () => {
    const on = { notificationAccess: true, listenerConnected: false };
    expect(listenerDropped(on, LISTENER_WAIT_MS)).toBe(true);
    expect(listenerDropped(on, 1000)).toBe(false);
    expect(listenerDropped({ ...on, listenerConnected: true }, LISTENER_WAIT_MS)).toBe(false);
    expect(listenerDropped({ ...on, notificationAccess: false }, LISTENER_WAIT_MS)).toBe(false);
  });
});

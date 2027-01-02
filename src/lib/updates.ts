import type { AppVersion, BusyReason, CatchUpResult } from './native';

/**
 * Paishe's side of updates, pure logic only (tested). Paishe never goes online: the separate Paishe
 * Updater app downloads and installs. See DECISIONS.md, "Updates".
 */

export const UPDATE_HINT = 'Updates come through the Paishe Updater app. Paishe itself stays offline.';

export function versionLabel(v: Pick<AppVersion, 'versionName' | 'versionCode'>): string {
  return `Paishe ${v.versionName} (${v.versionCode})`;
}

const BUSY_TEXT: Record<BusyReason, string> = {
  popup: 'the popup',
  scan: 'an SMS scan',
  import: 'a statement import',
  restore: 'a restore',
};

export function busyText(reason: BusyReason | null): string {
  return (reason && BUSY_TEXT[reason]) || 'something';
}

export function busyMessage(reason: BusyReason | null): string {
  return `Paishe is busy with ${busyText(reason)}. Try again when it finishes.`;
}

/**
 * Show "What's new" now? Only after an update: the version that ran last time is lower than this one.
 * Nothing stored yet means a fresh install (show nothing), unless Android says the app was updated
 * since it was installed: that is an update from 0.9.1 or older, which didn't store anything.
 */
export function shouldShowWhatsNew(a: {
  stored: number | null;
  current: number;
  firstInstallTime: number;
  lastUpdateTime: number;
}): boolean {
  if (a.stored == null) return a.lastUpdateTime > a.firstInstallTime;
  return a.stored < a.current;
}

export const CATCH_UP_OVERLAP_MS = 30 * 60 * 1000;
export const CATCH_UP_MAX_BACK_MS = 7 * 24 * 60 * 60 * 1000;

/**
 * Where the check for SMS missed during the update starts: at the last SMS Paishe processed, or at the
 * update if that is earlier (nothing processed since), 30 minutes before, and at most 7 days back.
 * The overlap is safe: the scan's usual rules keep out SMS Paishe already has.
 */
export function catchUpSince(a: { now: number; lastUpdateTime: number; lastSmsAt: number | null }): number {
  const at = a.lastSmsAt == null ? a.lastUpdateTime : Math.min(a.lastSmsAt, a.lastUpdateTime);
  return Math.min(a.now, Math.max(at - CATCH_UP_OVERLAP_MS, a.now - CATCH_UP_MAX_BACK_MS));
}

const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

export function catchUpMessage(r: CatchUpResult): string {
  switch (r.status) {
    case 'noPermission':
      return 'Could not check missed SMS: Paishe is not allowed to read SMS. Allow "Read old SMS" below, then check again.';
    case 'scanOpen':
      return 'Could not check missed SMS: an old-messages scan is still open. Finish or cancel it in Scan old messages, then check again.';
    case 'stopped':
      return 'The check for missed SMS was stopped. Check again when you like.';
    case 'done': {
      if (r.added === 0 && r.unclear === 0) return 'Checked missed SMS: nothing missed.';
      const parts = [];
      if (r.added > 0) parts.push(`${plural(r.added, 'new payment', 'new payments')} added`);
      if (r.unclear > 0) parts.push(`${plural(r.unclear, 'unclear message', 'unclear messages')} in Needs review`);
      return `Checked missed SMS: ${parts.join(', ')}.`;
    }
  }
}

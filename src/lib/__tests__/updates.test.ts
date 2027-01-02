import {
  busyMessage,
  busyText,
  CATCH_UP_MAX_BACK_MS,
  CATCH_UP_OVERLAP_MS,
  catchUpMessage,
  catchUpSince,
  shouldShowWhatsNew,
  versionLabel,
} from '../updates';
import { notesFor, WHATS_NEW } from '../whatsNew';

const HOUR = 3600_000;
const DAY = 24 * HOUR;

describe('what is new after an update', () => {
  const installed = 1_700_000_000_000;

  it('fresh install: nothing stored, never updated -> not shown', () => {
    expect(shouldShowWhatsNew({ stored: null, current: 1000, firstInstallTime: installed, lastUpdateTime: installed })).toBe(false);
  });

  it('update from 0.9.1 (stored nothing) -> shown', () => {
    expect(shouldShowWhatsNew({ stored: null, current: 1000, firstInstallTime: installed, lastUpdateTime: installed + 10 * DAY })).toBe(true);
  });

  it('shown once: the same version again -> not shown', () => {
    expect(shouldShowWhatsNew({ stored: 1000, current: 1000, firstInstallTime: installed, lastUpdateTime: installed + DAY })).toBe(false);
  });

  it('a later update -> shown', () => {
    expect(shouldShowWhatsNew({ stored: 1000, current: 1001, firstInstallTime: installed, lastUpdateTime: installed + DAY })).toBe(true);
  });

  it('a lower stored version than ever installed is still an update; a higher one is not', () => {
    expect(shouldShowWhatsNew({ stored: 901, current: 1000, firstInstallTime: installed, lastUpdateTime: installed })).toBe(true);
    expect(shouldShowWhatsNew({ stored: 1001, current: 1000, firstInstallTime: installed, lastUpdateTime: installed + DAY })).toBe(false);
  });

  it('has notes for 0.10.0 and none for unknown versions', () => {
    expect(notesFor('0.10.0').length).toBeGreaterThanOrEqual(3);
    expect(notesFor('v0.10.0')).toEqual(notesFor('0.10.0'));
    expect(notesFor('9.9.9')).toEqual([]);
    for (const lines of Object.values(WHATS_NEW)) for (const l of lines) expect(l.length).toBeLessThanOrEqual(140);
  });
});

describe('check for SMS missed during the update', () => {
  const now = 1_800_000_000_000;

  it('starts 30 minutes before the last SMS Paishe processed', () => {
    const last = now - 3 * HOUR;
    expect(catchUpSince({ now, lastUpdateTime: now - 5 * 60_000, lastSmsAt: last })).toBe(last - CATCH_UP_OVERLAP_MS);
  });

  it('an SMS processed after the update (before the first open) does not skip the update time', () => {
    const update = now - HOUR;
    expect(catchUpSince({ now, lastUpdateTime: update, lastSmsAt: now - 10 * 60_000 })).toBe(update - CATCH_UP_OVERLAP_MS);
  });

  it('no SMS ever: from the update time', () => {
    expect(catchUpSince({ now, lastUpdateTime: now - HOUR, lastSmsAt: null })).toBe(now - HOUR - CATCH_UP_OVERLAP_MS);
  });

  it('never more than 7 days back, never in the future', () => {
    expect(catchUpSince({ now, lastUpdateTime: now - 60_000, lastSmsAt: now - 90 * DAY })).toBe(now - CATCH_UP_MAX_BACK_MS);
    expect(catchUpSince({ now, lastUpdateTime: now + DAY, lastSmsAt: null })).toBeLessThanOrEqual(now);
  });

  it('says what happened in one plain line', () => {
    const base = { added: 0, already: 0, unclear: 0, checked: 12 };
    expect(catchUpMessage({ ...base, status: 'done' })).toBe('Checked missed SMS: nothing missed.');
    expect(catchUpMessage({ ...base, status: 'done', added: 2 })).toBe('Checked missed SMS: 2 new payments added.');
    expect(catchUpMessage({ ...base, status: 'done', added: 1, unclear: 1 })).toBe(
      'Checked missed SMS: 1 new payment added, 1 unclear message in Needs review.',
    );
    expect(catchUpMessage({ ...base, status: 'noPermission' })).toMatch(/not allowed to read SMS/);
    expect(catchUpMessage({ ...base, status: 'scanOpen' })).toMatch(/Scan old messages/);
    expect(catchUpMessage({ ...base, status: 'stopped' })).toMatch(/stopped/);
  });
});

describe('update button', () => {
  it('names what Paishe is busy with', () => {
    expect(busyMessage('popup')).toBe('Paishe is busy with the popup. Try again when it finishes.');
    expect(busyText('scan')).toBe('an SMS scan');
    expect(busyText('import')).toBe('a statement import');
    expect(busyText('restore')).toBe('a restore');
    expect(busyText(null)).toBe('something');
  });

  it('shows the version like "Paishe 0.10.0 (1000)"', () => {
    expect(versionLabel({ versionName: '0.10.0', versionCode: 1000 })).toBe('Paishe 0.10.0 (1000)');
  });
});

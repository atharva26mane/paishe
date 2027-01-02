/**
 * "What's new" lines for each version, shown once after an update. Short and plain. Add an entry with
 * every release; a version without one shows only the permission check and the missed-SMS check.
 */
export const WHATS_NEW: Record<string, string[]> = {
  '0.10.0': [
    'Paishe now has its own private signing key. This update moved to it and kept all your data.',
    'New Paishe Updater app: it checks for a new version once a day and installs only when you tap.',
    'Settings → Check for update opens Paishe Updater. Paishe itself still has no internet access.',
    'Smaller app: it is now built only for phones like yours (arm64).',
  ],
};

/** Lines for this version ("0.10.0", or "v0.10.0"), or none. */
export function notesFor(version: string): string[] {
  return WHATS_NEW[version.trim().replace(/^v/, '')] ?? [];
}

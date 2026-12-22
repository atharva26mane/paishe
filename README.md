# Paishe

Personal, 100% offline Android money tracker. Reads bank SMS and UPI app alerts on the phone, pops up over any
app to ask what each payment was, and keeps everything in local SQLite. No internet permission at all.

- **Download:** latest APK on the [Releases](../../releases) page.
- **Build:** GitHub Actions only (`.github/workflows/android.yml`): typecheck, lint, Jest, Kotlin parser tests,
  release APK, INTERNET check, emulator popup test, GitHub Release on `v*` tags.
- **Install blocked by Google Play Protect?** Google blocks apps that ask for SMS or notification access when
  they are installed from a browser or file manager. Paishe needs both (that's the whole point), so this can't be
  changed inside the app. Either install from a laptop: `adb install -r paishe-vX.Y.Z.apk` (keeps your data),
  or on the phone open Play Store → profile → Play Protect → ⚙ → turn off "Scan apps with Play Protect", install,
  and turn it back on.
- **Signing key (once):** `bash scripts/setup-signing-key.sh` (or `scripts/setup-signing-key.ps1` on Windows).
- **Choices:** see [DECISIONS.md](DECISIONS.md).

Native detection, parsing, saving, popup and notifications are Kotlin in `modules/paishe-native` and work with
the app closed. Screens are Expo Router + React Native in `src/`.

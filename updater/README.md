# Paishe Updater

A small separate Android app (`com.paishe.updater`, Kotlin, plain Android views, no libraries) that installs new
versions of Paishe, and of itself, from this repo's GitHub Releases. Paishe itself keeps having no INTERNET permission.
The fixed rules it follows (feed format, network rules, checks, Paishe's "busy" provider) are in the updates contract.

- Reads only `https://github.com/atharva26mane/paishe/releases/latest/download/latest.json`, HTTPS/443, GET, no cookies.
  Redirects are followed by hand, at most 5, and only to this repo's releases on github.com or to GitHub's download
  storage (`objects.githubusercontent.com`, `release-assets.githubusercontent.com`).
- Downloads only when he taps Update. Before installing: size, SHA-256, package name, versionCode (must match the feed
  and be higher than installed), and signing key (the APK's signer must be the Updater's own signer; the installed app's
  key must be the same or in the APK's rotation history). Any failure: nothing installed, file deleted, clear error.
- Right before installing Paishe it asks Paishe's status provider; if Paishe is busy (popup, SMS scan, import,
  restore) it refuses. An older Paishe without the provider is not asked.
- Once a day (JobScheduler, persisted, any network) it reads latest.json only and shows one quiet notification per new
  versionCode. It never downloads in the background.

## Permissions and why

| Permission | Why |
| --- | --- |
| INTERNET | Read latest.json and download APKs from GitHub Releases |
| ACCESS_NETWORK_STATE | Say "No internet" at once; the daily job waits for a network |
| REQUEST_INSTALL_PACKAGES | Hand the checked APK to Android's installer |
| POST_NOTIFICATIONS | The one quiet "new version" notification |
| RECEIVE_BOOT_COMPLETED | Keep the daily job after a phone restart |
| com.paishe.app.permission.UPDATE_STATUS | Ask Paishe whether it is busy (signature permission, declared by both apps) |

No SMS, no notification access, no storage, no sharedUserId, `allowBackup=false`, no cleartext traffic.

## Layout

- `app/src/main/java/com/paishe/updater/logic/`: all the rules, in plain Kotlin with no Android classes (feed parsing,
  address rules, download with size/SHA-256/cancel, signer comparison, error messages, daily decision).
- `app/src/main/java/com/paishe/updater/`: the Android glue (screen, installer, job, notification).
- `app/src/network/java`: release (and debug) builds read GitHub. `app/src/e2e/java`: the e2e build type reads a folder.
- `version.properties`: the Updater's own versionName / versionCode.

## Tests

Logic tests run on a plain JVM (no Android SDK needed), with a local HTTP server for the network cases (normal, cut
midway, bigger than announced, wrong SHA-256, redirect to another host, too many redirects, timeout, no internet):

    gradle -p updater/logic-test-harness test

In CI, with the Android SDK, the same tests also run as `gradle -p updater :app:testReleaseUnitTest :app:testE2eUnitTest`.

## Build and signing (CI)

    gradle -p updater :app:assembleRelease   # app/build/outputs/apk/release/app-release-unsigned.apk
    gradle -p updater :app:assembleE2e       # app/build/outputs/apk/e2e/app-e2e-unsigned.apk (tests only)

The build file has no signing config and no debug-key fallback. CI signs the unsigned release APK with `apksigner` and
the private key from GitHub Secrets (new key only, no rotation lineage needed for the Updater), checks the fingerprint,
and names it `paishe-updater-v<versionName>.apk`. Raise `versionCode` in `version.properties` for every Updater release.

## e2e build type (emulator tests only)

`BuildConfig.E2E` is true and the feed comes from `files/e2e-feed/` instead of GitHub (`src/e2e`, not in release APKs):

- `files/e2e-feed/latest.json`: the feed (same rules as the real one).
- An apk address `https://github.com/atharva26mane/paishe/releases/download/vX/name.apk` is read from
  `files/e2e-feed/name.apk`.
- `files/e2e-feed/offline`: every fetch fails as "No internet".
- `files/e2e-feed/cut`: the copy stops halfway ("download cut").

Everything else (size, SHA-256, package, version, signer, Paishe busy) runs exactly as in release. Put files there with
`adb shell run-as com.paishe.updater`. A feed whose versionCode is not higher than installed shows "Up to date" and no
Update button; to reach the refusal itself use an APK whose own versionCode differs from the feed ("not right").

Screen ids for `uiautomator dump`: `status_paishe`, `status_updater`, `notes_paishe`, `notes_updater`, `update_paishe`,
`update_updater`, `progress_text`, `progress_bar`, `cancel_button`, `error_text` (content description ends with the
stable error code in brackets, e.g. `[no_internet]`), `info_text`, `check_button`, `permission_text`, `permission_button`.
Status text lines: `Installed: <name> (<code>)` or `Installed: not installed`, and `Newest: <name> (<code>), <size>`.

Error codes: `no_internet`, `too_slow`, `no_space`, `cancelled`, `download_cut`, `bad_file`, `wrong_key`, `not_newer`,
`bad_info`, `site`, `not_allowed`, `old_android`, `no_install_permission`, `busy`, `install_failed`.

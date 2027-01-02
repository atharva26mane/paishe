# Paishe updates: shared contract (Paishe app, Paishe Updater app, CI)

Everything here is fixed. If something must change, report it back instead of changing it.

## Apps
- Paishe: package `com.paishe.app` (Expo / React Native, native Kotlin module in `modules/paishe-native`).
  HARD RULE: Paishe never gets the INTERNET permission and no network library. CI fails the build if it does.
- Paishe Updater: package `com.paishe.updater`, a small separate native Kotlin Android app in `updater/` of the same repo.
  Signed with the same private key as Paishe. No sharedUserId. It never receives or reads any Paishe data.

## Versions
- Paishe versionCode = major*10000 + minor*100 + patch of package.json version (app.config.ts). Next Paishe release: 0.10.0 (versionCode 1000).
- Updater version lives in `updater/version.properties` (versionName=1.0.0, versionCode=1).

## Release feed (written by CI, read by the Updater)
Each GitHub Release of `atharva26mane/paishe` (tag `v<paishe version>`) has these assets:
- `paishe-v<ver>-arm64.apk` (Paishe, arm64-v8a only)
- `paishe-updater-v<updaterVer>.apk`
- `latest.json`

Feed address (the only starting address the Updater ever opens for the feed):
`https://github.com/atharva26mane/paishe/releases/latest/download/latest.json`

latest.json:
```json
{
  "schema": 1,
  "tag": "v0.10.0",
  "releasePage": "https://github.com/atharva26mane/paishe/releases/tag/v0.10.0",
  "apps": [
    {
      "package": "com.paishe.app",
      "versionCode": 1000,
      "versionName": "0.10.0",
      "apk": "https://github.com/atharva26mane/paishe/releases/download/v0.10.0/paishe-v0.10.0-arm64.apk",
      "size": 36123456,
      "sha256": "64 lowercase hex chars",
      "notes": ["short line", "short line"]
    },
    {
      "package": "com.paishe.updater",
      "versionCode": 1,
      "versionName": "1.0.0",
      "apk": "https://github.com/atharva26mane/paishe/releases/download/v0.10.0/paishe-updater-v1.0.0.apk",
      "size": 1234567,
      "sha256": "...",
      "notes": ["..."]
    }
  ]
}
```
Rules the Updater enforces on it: schema == 1; each app entry's `package` is one of the two; `apk` must match
`^https://github\.com/atharva26mane/paishe/releases/download/v[0-9]+\.[0-9]+\.[0-9]+/[A-Za-z0-9._-]{1,100}\.apk$`;
sha256 64 lowercase hex; size between 100 KB and the per-app maximum (Paishe 150 MB, Updater 30 MB); notes: up to 20
strings, each trimmed and cut to 300 chars; versionName up to 40 chars. latest.json itself at most 64 KB. Unknown keys ignored.
Anything wrong = "bad update info" error, nothing is downloaded.

## Network rules (Updater)
- HTTPS only, port 443 only, no user info in the URL, GET only, no cookies, no auth headers.
- Starting addresses allowed: host `github.com`, path starting with `/atharva26mane/paishe/releases/`.
- Redirects: follow at most 5, manually (instanceFollowRedirects = false). A redirect target is allowed only if it is
  HTTPS/443 and either (a) github.com with path starting `/atharva26mane/paishe/releases/`, or
  (b) host exactly `objects.githubusercontent.com` or `release-assets.githubusercontent.com` (GitHub's own download
  storage). Nothing else, ever.

## Checks before installing (Updater), all must pass
1. Downloaded byte count == `size` (stop as soon as it goes above).
2. SHA-256 == `sha256`.
3. `PackageManager.getPackageArchiveInfo(file, GET_SIGNING_CERTIFICATES)`: packageName == the entry's package; longVersionCode == entry's versionCode.
4. versionCode is higher than the installed version of that package (or the package is not installed; only allowed for Paishe if he chooses "install").
5. Signing key: the APK's current signer (signingInfo.apkContentsSigners, SHA-256 of the cert) must equal the Updater's
   OWN current signing cert (the Updater pins itself at runtime: same private key). And if the target app is installed,
   its current signer must be the same cert or appear in the APK's signingCertificateHistory (key rotation).
Any failure: refuse, delete the file, show a clear error.

## Paishe "busy" status (so the Updater never installs Paishe in the middle of something)
- Permission `com.paishe.app.permission.UPDATE_STATUS`, protectionLevel `signature`.
  BOTH apps declare `<permission android:name="com.paishe.app.permission.UPDATE_STATUS" android:protectionLevel="signature" />`
  (so install order does not matter) and the Updater also has `<uses-permission>` for it.
- Paishe exports a ContentProvider, authority `com.paishe.app.updatestatus`, `android:exported="true"`,
  `android:permission="com.paishe.app.permission.UPDATE_STATUS"`. In `call(method, arg, extras)` it ALSO checks
  `context.checkCallingPermission(...) == PERMISSION_GRANTED` itself (call() is not covered by the manifest permission).
  Only method `"status"` is supported. It returns a Bundle with exactly:
  - `"busy"`: Boolean
  - `"reason"`: String or null, one of `"popup"`, `"scan"`, `"import"`, `"restore"`.
  query/insert/update/delete/getType return null / 0 and never expose anything. No Paishe data ever leaves.
- Updater: right before committing the install of Paishe it calls
  `contentResolver.call(Uri.parse("content://com.paishe.app.updatestatus"), "status", null, null)`.
  busy == true: refuse with "Paishe is busy (…). Try again when it finishes." Provider missing (old Paishe, e.g. 0.9.1) or
  SecurityException: go on (cannot know), no error.

## Opening the Updater from Paishe
- Paishe manifest: `<queries><package android:name="com.paishe.updater" /></queries>`.
- Paishe starts `Intent("com.paishe.updater.action.CHECK_NOW").setPackage("com.paishe.updater")` with FLAG_ACTIVITY_NEW_TASK.
  No extras, no data. If the Updater is not installed (ActivityNotFoundException or resolveActivity null), Paishe opens
  `https://github.com/atharva26mane/paishe/releases/latest` with ACTION_VIEW (browser; Paishe itself still has no INTERNET).
- Updater's main activity is exported and has intent filters for MAIN/LAUNCHER and for action
  `com.paishe.updater.action.CHECK_NOW` (category DEFAULT). That action means: check now and show the result.

## Signing (CI only)
- Old key: the public React Native debug key (what 0.9.1 used). New key: his private key from GitHub Secrets.
- Paishe release APKs: signed with apksigner, old key + `--next-signer` new key + `--lineage` (APK Signature Scheme v3.1
  rotation, rollback capability of the old key OFF). Updater APKs: new key only.
- Pull-request builds use a throwaway test key made in CI, never released.

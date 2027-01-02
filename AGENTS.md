# Paishe: notes for coding agents

- Expo SDK 58, React Native 0.88, Expo Router (`src/app`), TypeScript. Android only. Prebuild (CNG): never edit `android/`.
- Use `EXPO_OFFLINE=1 npx expo install <pkg>` to get SDK-matched versions. `.npmrc` has `legacy-peer-deps=true`.
- Native core: `modules/paishe-native/android` (Kotlin). Pure logic in `logic/` (parser, dedupe, money) is unit tested
  with JUnit in `src/test`. CI runs `./gradlew :paishe-native:test` after prebuild.
- DB: one native SQLite connection (`core/PaisheDb.kt`). JS uses `src/lib/db.ts` → native `dbQuery/dbRun/dbBatch`.
  Schema changes = a new migration step in `Migrations` + bump `SCHEMA_VERSION`.
- HARD RULE: no INTERNET permission, no network libraries, no analytics. CI fails if INTERNET is in the APK.
- Record small choices in DECISIONS.md. Keep UI plain.
- Updates: separate app `updater/` (Paishe Updater, plain Kotlin). Contract in docs/UPDATES.md. Release APKs are built
  UNSIGNED and signed in CI by scripts/ci/sign.sh (old debug key -> his key, v3.1 rotation). No debug-key fallback.
  CI refuses to release unless his key's fingerprint equals signing/release-cert-sha256.txt. Releases: arm64 Paishe APK,
  Updater APK, latest.json, published only after all tests (including scripts/e2e-update.sh on Android 16) pass.
- Checks before merge: `npm run typecheck && npm run lint && npx jest`, Kotlin tests, APK build.

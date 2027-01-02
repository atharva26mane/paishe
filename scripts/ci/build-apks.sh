#!/usr/bin/env bash
# Signs the unsigned APKs of one CI build and puts them into out/test (emulator tests) and out/release (GitHub Release).
# Run from the repo root after:
#   android/app/build/outputs/apk/release/app-{arm64-v8a,x86_64}-release-unsigned.apk   Paishe (versionCode N)
#   $PAISHE_NEXT_UNSIGNED                                                          Paishe x86_64 with versionCode N+1
#   updater/app/build/outputs/apk/{release,e2e}/app-*-unsigned.apk, $UPDATER_E2E_NEXT_UNSIGNED (versionCode + 1)
#
# Keys:
#   old key  android/app/debug.keystore (made by prebuild: the public React Native debug key; Paishe 0.9.1 has it)
#   TEST     a throwaway key made here, for everything the emulator tests install. Never released.
#   WRONG    another throwaway key, for the "signed with another key" test.
#   REAL     his key, from GitHub Secrets (PAISHE_KEYSTORE_BASE64 + passwords). Only out/release is signed with it.
set -euo pipefail
ROOT=$(pwd)
TMP="${RUNNER_TEMP:-$(mktemp -d)}/keys"
mkdir -p "$TMP" out/test out/release
PA="android/app/build/outputs/apk/release"
UA="updater/app/build/outputs/apk"
VERSION=$(node -p "require('./package.json').version")
CODE=$(node -e "const [a,b,c]=require('./package.json').version.split('.').map(Number);console.log(a*10000+b*100+c)")
UVERSION=$(sed -n 's/^versionName=//p' updater/version.properties | tr -d ' \r')
DEBUG_FP=$(tr -d ' \r\n' < signing/debug-cert-sha256.txt)
WANT_FP=$(tr -d ' \r\n' < signing/release-cert-sha256.txt)

export OLD_KS="$ROOT/android/app/debug.keystore"
fp_of() { keytool -list -v -keystore "$1" -storepass:env "$2" -alias "$3" 2>/dev/null | sed -n 's/.*SHA256: *//p' | head -1 | tr -d ':' | tr 'A-F' 'a-f'; }
OLD_FP=$(keytool -list -v -keystore "$OLD_KS" -storepass android 2>/dev/null | sed -n 's/.*SHA256: *//p' | head -1 | tr -d ':' | tr 'A-F' 'a-f')
[ "$OLD_FP" = "$DEBUG_FP" ] || { echo "::error::android/app/debug.keystore is not the React Native debug key that Paishe 0.9.1 has ($OLD_FP)"; exit 1; }

make_key() { # make_key <file> <alias> <password env name>
  keytool -genkeypair -keystore "$1" -storetype PKCS12 -alias "$2" -keyalg RSA -keysize 2048 -validity 3650 \
    -storepass:env "$3" -keypass:env "$3" -dname "CN=Paishe CI test key, O=Not for release" >/dev/null 2>&1
}
use_key() { # use_key <file> <alias> <store password env> <key password env>
  export NEW_KS="$1" NEW_ALIAS="$2"
  NEW_KS_PASS="${!3}"; NEW_KEY_PASS="${!4}"; export NEW_KS_PASS NEW_KEY_PASS
}
TEST_PASS=$(openssl rand -hex 16); WRONG_PASS=$(openssl rand -hex 16); export TEST_PASS WRONG_PASS
make_key "$TMP/test.p12" test TEST_PASS
make_key "$TMP/wrong.p12" wrong WRONG_PASS
TEST_FP=$(fp_of "$TMP/test.p12" TEST_PASS test)

# ---- test set (emulator only) ----
use_key "$TMP/test.p12" test TEST_PASS TEST_PASS
bash scripts/ci/sign.sh lineage "$TMP/test.lineage"
bash scripts/ci/sign.sh rotated "$PA/app-x86_64-release-unsigned.apk" out/test/paishe-rotated-test.apk "$TMP/test.lineage"
bash scripts/ci/sign.sh rotated "$PAISHE_NEXT_UNSIGNED" out/test/paishe-next-test.apk "$TMP/test.lineage"
bash scripts/ci/sign.sh single "$UA/e2e/app-e2e-unsigned.apk" out/test/updater-e2e.apk
bash scripts/ci/sign.sh single "$UPDATER_E2E_NEXT_UNSIGNED" out/test/updater-e2e-next.apk
bash scripts/ci/sign.sh single "$UA/release/app-release-unsigned.apk" out/test/updater-release-test.apk
# signed only with the old public key: must be refused once a phone has the new Paishe
bash scripts/ci/sign.sh oldonly "$PA/app-x86_64-release-unsigned.apk" out/test/paishe-oldkey.apk
use_key "$TMP/wrong.p12" wrong WRONG_PASS WRONG_PASS
bash scripts/ci/sign.sh single "$PA/app-x86_64-release-unsigned.apk" out/test/paishe-wrongkey.apk

python3 scripts/ci/apkcert.py out/test/paishe-rotated-test.apk --expect v2="$DEBUG_FP" --expect v31="$TEST_FP"
python3 scripts/ci/apkcert.py out/test/updater-e2e.apk --expect v2="$TEST_FP" --expect v3="$TEST_FP"
python3 scripts/ci/apkcert.py out/test/paishe-oldkey.apk --expect v2="$DEBUG_FP"

# ---- release set (his key) ----
STATUS=nokey
REAL_ALIAS="${PAISHE_KEY_ALIAS:-paishe}"
if [ -n "${PAISHE_KEYSTORE_BASE64:-}" ]; then
  echo "$PAISHE_KEYSTORE_BASE64" | base64 -d > "$TMP/real.p12"
  REAL_FP=$(fp_of "$TMP/real.p12" PAISHE_KEYSTORE_PASSWORD "$REAL_ALIAS")
  [ -n "$REAL_FP" ] || { echo "::error::his key from GitHub Secrets could not be opened (wrong password or alias?)"; exit 1; }
  # The fingerprint is public (it is inside every signed APK). It goes into signing/release-cert-sha256.txt once.
  echo "His release key's certificate SHA-256 (public): $REAL_FP"
  if [ "$WANT_FP" = "$REAL_FP" ]; then STATUS=match; elif [ "$WANT_FP" = UNSET ]; then STATUS=unset; else STATUS=mismatch; fi
  use_key "$TMP/real.p12" "$REAL_ALIAS" PAISHE_KEYSTORE_PASSWORD PAISHE_KEY_PASSWORD
  bash scripts/ci/sign.sh lineage "$TMP/real.lineage"
  bash scripts/ci/sign.sh rotated "$PA/app-arm64-v8a-release-unsigned.apk" "out/release/paishe-v${VERSION}-arm64.apk" "$TMP/real.lineage"
  bash scripts/ci/sign.sh single "$UA/release/app-release-unsigned.apk" "out/release/paishe-updater-v${UVERSION}.apk"
  # for the emulator key-move test with his real key (x86_64 build, not released)
  bash scripts/ci/sign.sh rotated "$PA/app-x86_64-release-unsigned.apk" out/test/paishe-rotated-real.apk "$TMP/real.lineage"
  python3 scripts/ci/apkcert.py "out/release/paishe-v${VERSION}-arm64.apk" --expect v2="$DEBUG_FP" --expect v31="$REAL_FP"
  python3 scripts/ci/apkcert.py "out/release/paishe-updater-v${UVERSION}.apk" --expect v2="$REAL_FP" --expect v3="$REAL_FP"
  echo "$REAL_FP" > out/release/cert.txt
  rm -f "$TMP/real.p12" "$TMP/real.lineage"
else
  echo "::warning::His signing key is not in GitHub Secrets yet (PAISHE_KEYSTORE_BASE64). Nothing can be released."
fi
echo "$STATUS" > out/release/key-status.txt
echo "$VERSION" > out/release/version.txt
echo "$CODE" > out/release/code.txt
echo "$UVERSION" > out/release/updater-version.txt
sed -n 's/^versionCode=//p' updater/version.properties | tr -d ' \r' > out/release/updater-code.txt
rm -f "$TMP"/*.p12 "$TMP"/*.lineage*
echo "Key status: $STATUS"
ls -l out/test out/release

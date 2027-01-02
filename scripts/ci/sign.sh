#!/usr/bin/env bash
# Signs APKs with apksigner. The build itself makes UNSIGNED APKs (plugins/withReleaseSigning.js, updater/app/build.gradle.kts).
#
#   sign.sh lineage <out.lineage>
#       Makes the key-rotation lineage: OLD key (public React Native debug key, what Paishe 0.9.1 has) hands over to NEW.
#       The OLD key keeps its "installed data" capability (so his data stays) but loses "rollback": once a phone has the
#       new Paishe, Android 13+ refuses any later APK signed only with the OLD key.
#   sign.sh rotated <in.apk> <out.apk> <lineage>
#       Paishe: v2/v3.0 by OLD (Android 8-12), v3.1 by NEW with the lineage (Android 13+, his S23).
#   sign.sh single <in.apk> <out.apk>
#       Paishe Updater and test APKs: NEW key only (v2 + v3).
#   sign.sh oldonly <in.apk> <out.apk>
#       Test only: the OLD public key alone (what an attacker could make). Must be refused after the update.
#
# Keys come from the environment (never from the command line, so they are in no log):
#   OLD_KS                       the debug keystore (android/app/debug.keystore; alias androiddebugkey, password android)
#   NEW_KS NEW_ALIAS             his key (or a throwaway test key), passwords in NEW_KS_PASS and NEW_KEY_PASS
set -euo pipefail
BT=$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)
APKSIGNER="${BT}apksigner"
ZIPALIGN="${BT}zipalign"
OLD=(--ks "$OLD_KS" --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android)
NEW=(--ks "$NEW_KS" --ks-key-alias "$NEW_ALIAS" --ks-pass env:NEW_KS_PASS --key-pass env:NEW_KEY_PASS)
COMMON=(--v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false)

align() {
  # -P 16: native libraries stay aligned to 16 KB pages (newer Androids need that); -f: overwrite
  "$ZIPALIGN" -P 16 -f 4 "$1" "$2"
}

case "$1" in
  lineage)
    tmp=$(mktemp -d)
    "$APKSIGNER" rotate --out "$tmp/first.lineage" --old-signer "${OLD[@]}" --new-signer "${NEW[@]}"
    # Capabilities of the OLD key in the lineage: keep his data, no rollback to the old key.
    "$APKSIGNER" lineage --in "$tmp/first.lineage" --out "$2" \
      --signer "${OLD[@]}" --set-installed-data true --set-shared-uid true --set-permission true --set-rollback false --set-auth true
    # apksigner writes --out only when a capability changed; these are already its defaults (rollback is off by default).
    [ -f "$2" ] || cp "$tmp/first.lineage" "$2"
    rm -rf "$tmp"
    echo "Lineage:"
    "$APKSIGNER" lineage --in "$2" --print-certs -v | tee "$2.txt"
    # Make sure rollback really is off for the old key (signer #1, printed first). The emulator test checks it for real.
    first=$(grep -i "rollback" "$2.txt" | head -1 || true)
    if [ -z "$first" ]; then echo "::warning::could not read the rollback capability from apksigner's output"
    elif echo "$first" | grep -qi "true"; then echo "::error::the old key still has the rollback capability"; exit 1
    fi
    ;;
  rotated)
    tmp=$(mktemp -d)
    align "$2" "$tmp/aligned.apk"
    "$APKSIGNER" sign "${COMMON[@]}" "${OLD[@]}" --next-signer "${NEW[@]}" --lineage "$4" --out "$3" "$tmp/aligned.apk"
    "$APKSIGNER" verify --verbose "$3" | grep -E "Verified|Number of signers" || true
    rm -rf "$tmp"
    ;;
  single)
    tmp=$(mktemp -d)
    align "$2" "$tmp/aligned.apk"
    "$APKSIGNER" sign "${COMMON[@]}" "${NEW[@]}" --out "$3" "$tmp/aligned.apk"
    "$APKSIGNER" verify --verbose "$3" | grep -E "Verified|Number of signers" || true
    rm -rf "$tmp"
    ;;
  oldonly)
    tmp=$(mktemp -d)
    align "$2" "$tmp/aligned.apk"
    "$APKSIGNER" sign "${COMMON[@]}" "${OLD[@]}" --out "$3" "$tmp/aligned.apk"
    rm -rf "$tmp"
    ;;
  *)
    echo "usage: sign.sh lineage|rotated|single|oldonly ..."; exit 2 ;;
esac

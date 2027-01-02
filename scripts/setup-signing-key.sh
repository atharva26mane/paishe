#!/usr/bin/env bash
# Paishe: make YOUR fixed signing key, once, on your laptop.
#
# - Creates paishe-release.jks in ~/paishe-signing-key (your own copy, keep it safe).
# - You type the password yourself (nobody else sees it).
# - Uploads the key + password to the repo's GitHub Secrets so every APK is signed the same way
#   and installs as an update over the old one without losing data.
#
# Needs: Java (keytool) and the GitHub CLI (gh), logged in: gh auth login
# Run:   bash scripts/setup-signing-key.sh
set -euo pipefail
REPO="atharva26mane/paishe"
OUT="$HOME/paishe-signing-key"
mkdir -p "$OUT"
cd "$OUT"
if [ -f paishe-release.jks ]; then
  echo "A key already exists in $OUT. Never make a second one. Stopping."
  exit 1
fi
read -r -s -p "Choose a password for the key (12+ characters, write it down): " PASS; echo
read -r -s -p "Type it again: " PASS2; echo
[ "$PASS" = "$PASS2" ] || { echo "Passwords don't match."; exit 1; }
[ ${#PASS} -ge 12 ] || { echo "Use at least 12 characters."; exit 1; }

keytool -genkeypair -keystore paishe-release.jks -storetype PKCS12 -alias paishe \
  -keyalg RSA -keysize 4096 -validity 36500 \
  -storepass "$PASS" -keypass "$PASS" -dname "CN=Paishe, O=Personal, C=IN"

base64 < paishe-release.jks | tr -d '\n' | gh secret set PAISHE_KEYSTORE_BASE64 -R "$REPO"
printf %s "$PASS" | gh secret set PAISHE_KEYSTORE_PASSWORD -R "$REPO"
printf %s "$PASS" | gh secret set PAISHE_KEY_PASSWORD -R "$REPO"
printf %s "paishe" | gh secret set PAISHE_KEY_ALIAS -R "$REPO"

echo
echo "Done. Your key: $OUT/paishe-release.jks (alias: paishe)."
echo "Back up that file + your password somewhere safe (e.g. Google Drive + a password manager)."
echo "Fingerprint (public, fine to share):"
keytool -list -v -keystore paishe-release.jks -storepass "$PASS" -alias paishe | grep "SHA256:"

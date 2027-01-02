# Signing

- `release-cert-sha256.txt`: SHA-256 of the certificate of his private Paishe release key (lower case, no colons).
  CI refuses to publish a release when the key in GitHub Secrets has another fingerprint. `UNSET` = no release possible.
  This value is public (every signed APK contains the certificate); the key itself is only in GitHub Secrets and his own copy.
- Old key: the public React Native debug key (`debug-cert-sha256.txt`). Paishe 0.9.1 and older were signed with it.
  From 0.10.0 on, Paishe APKs carry an APK Signature Scheme v3.1 rotation lineage: old key -> his key, with the old key's
  "rollback" capability off, so Android 13+ refuses any later APK signed only with the old key.
- Paishe Updater is signed with his key only.
- See scripts/ci/sign.sh.

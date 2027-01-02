// Release builds come out UNSIGNED. CI signs them afterwards with apksigner (scripts/ci/sign.sh):
// the old public debug key + his private key with a v3.1 key-rotation lineage, so the new key takes over
// without losing data. There is deliberately NO fallback to the debug key for release builds anymore:
// a release signed with a key anyone has would let anyone publish an "update" for Paishe.
//
// It also splits the release into one APK per CPU type: arm64-v8a (his Galaxy S23, the only one released)
// and x86_64 (only for the CI emulator tests). Both come from the same build and have the same versionCode.
const { withAppBuildGradle } = require('expo/config-plugins');

const SPLITS = `
    // Added by plugins/withReleaseSigning.js: one APK per CPU type.
    splits {
        abi {
            reset()
            enable true
            universalApk false
            include "arm64-v8a", "x86_64"
        }
    }`;

module.exports = function withReleaseSigning(config) {
  return withAppBuildGradle(config, (cfg) => {
    let src = cfg.modResults.contents;
    if (!src.includes('withReleaseSigning.js')) {
      // release build type: no signing config at all (unsigned APK), whatever the template had
      const before = src;
      src = src.replace(
        /(buildTypes\s*\{[\s\S]*?release\s*\{[\s\S]*?)signingConfig\s+[^\n]+\n/,
        `$1// No signing here: CI signs with apksigner (see plugins/withReleaseSigning.js).\n            signingConfig null\n`,
      );
      if (src === before) throw new Error('withReleaseSigning: release signingConfig not found in app/build.gradle');
      // the splits block goes right after "android {"
      src = src.replace(/\nandroid\s*\{/, (m) => `${m}${SPLITS}`);
      if (!src.includes('universalApk false')) throw new Error('withReleaseSigning: android block not found');
    }
    cfg.modResults.contents = src;
    return cfg;
  });
};

// Signs the release APK with the ONE fixed Paishe keystore (from GitHub Secrets, via env vars),
// so every new APK installs as an update over the old one. Falls back to debug signing locally.
const { withAppBuildGradle } = require('expo/config-plugins');

const RELEASE_SIGNING = `
        release {
            if (System.getenv("PAISHE_KEYSTORE_FILE")) {
                storeFile file(System.getenv("PAISHE_KEYSTORE_FILE"))
                storePassword System.getenv("PAISHE_KEYSTORE_PASSWORD")
                keyAlias System.getenv("PAISHE_KEY_ALIAS")
                keyPassword System.getenv("PAISHE_KEY_PASSWORD")
            }
        }`;

module.exports = function withReleaseSigning(config) {
  return withAppBuildGradle(config, (cfg) => {
    let src = cfg.modResults.contents;
    if (!src.includes('PAISHE_KEYSTORE_FILE')) {
      // add a release signing config next to the debug one
      src = src.replace(/signingConfigs\s*\{/, (m) => `${m}${RELEASE_SIGNING}`);
      // use it for release builds when the keystore is provided
      src = src.replace(
        /(buildTypes\s*\{[\s\S]*?release\s*\{[\s\S]*?)signingConfig\s+signingConfigs\.debug/,
        `$1signingConfig System.getenv("PAISHE_KEYSTORE_FILE") ? signingConfigs.release : signingConfigs.debug`,
      );
    }
    cfg.modResults.contents = src;
    return cfg;
  });
};

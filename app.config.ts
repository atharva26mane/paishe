import { ConfigContext, ExpoConfig } from 'expo/config';

import pkg from './package.json';

/** 0.3.1 -> 301. Must go up with every release so new APKs install as updates. */
function versionCode(v: string): number {
  const [major, minor, patch] = v.split('.').map((n) => parseInt(n, 10) || 0);
  return major * 10000 + minor * 100 + patch;
}

export default ({ config }: ConfigContext): ExpoConfig => ({
  ...config,
  name: 'Paishe',
  slug: 'paishe',
  scheme: 'paishe',
  version: pkg.version,
  orientation: 'portrait',
  icon: './assets/icon.png',
  userInterfaceStyle: 'automatic',
  android: {
    package: 'com.paishe.app',
    versionCode: versionCode(pkg.version),
    adaptiveIcon: {
      backgroundColor: '#1565C0',
      foregroundImage: './assets/android-icon-foreground.png',
      backgroundImage: './assets/android-icon-background.png',
      monochromeImage: './assets/android-icon-monochrome.png',
    },
    predictiveBackGestureEnabled: false,
    // HARD RULE: 100% offline. CI also checks the built APK.
    blockedPermissions: ['android.permission.INTERNET'],
  },
  plugins: [
    'expo-router',
    ['expo-build-properties', { android: { minSdkVersion: 26 } }],
    ['expo-local-authentication', { faceIDPermission: false }],
    './plugins/withReleaseSigning',
  ],
  experiments: { typedRoutes: false },
});

// Paishe's data stays only on his phone: no Google cloud backup and no phone-to-phone transfer by Android.
// (Paishe's own Backup screen, which writes a file he picks, still works.)
//   android:allowBackup="false"               Android 11 and older, and cloud backup
//   android:fullBackupContent="false"         older Auto Backup switch
//   android:dataExtractionRules=@xml/...      Android 12+: excludes everything from cloud backup AND device transfer
const fs = require('fs');
const path = require('path');
const { withAndroidManifest, withDangerousMod } = require('expo/config-plugins');

const RULES = `<?xml version="1.0" encoding="utf-8"?>
<!-- Added by plugins/withNoBackup.js: nothing of Paishe leaves the phone through Android's backup or transfer. -->
<data-extraction-rules>
  <cloud-backup>
    <exclude domain="root" path="." />
    <exclude domain="file" path="." />
    <exclude domain="database" path="." />
    <exclude domain="sharedpref" path="." />
    <exclude domain="external" path="." />
  </cloud-backup>
  <device-transfer>
    <exclude domain="root" path="." />
    <exclude domain="file" path="." />
    <exclude domain="database" path="." />
    <exclude domain="sharedpref" path="." />
    <exclude domain="external" path="." />
  </device-transfer>
</data-extraction-rules>
`;

module.exports = function withNoBackup(config) {
  config = withAndroidManifest(config, (cfg) => {
    const app = cfg.modResults.manifest.application[0];
    app.$['android:allowBackup'] = 'false';
    app.$['android:fullBackupContent'] = 'false';
    app.$['android:dataExtractionRules'] = '@xml/paishe_no_backup';
    return cfg;
  });
  return withDangerousMod(config, [
    'android',
    (cfg) => {
      const dir = path.join(cfg.modRequest.platformProjectRoot, 'app/src/main/res/xml');
      fs.mkdirSync(dir, { recursive: true });
      fs.writeFileSync(path.join(dir, 'paishe_no_backup.xml'), RULES);
      return cfg;
    },
  ]);
};

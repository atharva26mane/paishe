import React, { useEffect, useMemo, useState } from 'react';
import { View } from 'react-native';

import { Btn, Card, Field, ListRow, Screen, Section, T } from '../components/ui';
import { getJsonSetting, setJsonSetting } from '../lib/db';
import { KNOWN_APPS } from '../lib/apps';
import PaisheNative, { LaunchableApp } from '../lib/native';
import { useData } from '../lib/useData';

export default function WatchedApps() {
  const { data: watched, reload } = useData(() => getJsonSetting<string[]>('watched_packages', []));
  const [apps, setApps] = useState<LaunchableApp[] | null>(null);
  const [adding, setAdding] = useState(false);
  const [search, setSearch] = useState('');

  useEffect(() => {
    PaisheNative.listLaunchableApps().then(setApps).catch(() => setApps([]));
  }, []);

  const label = (pkg: string) => apps?.find((a) => a.packageName === pkg)?.label ?? KNOWN_APPS[pkg] ?? pkg;

  async function save(list: string[]) {
    await setJsonSetting('watched_packages', [...new Set(list)]);
    reload();
  }

  const candidates = useMemo(() => {
    const w = new Set(watched ?? []);
    const s = search.trim().toLowerCase();
    return (apps ?? [])
      .filter((a) => !w.has(a.packageName))
      .filter((a) => !s || a.label.toLowerCase().includes(s) || a.packageName.toLowerCase().includes(s));
  }, [apps, watched, search]);

  const notInstalledKnown = Object.keys(KNOWN_APPS).filter(
    (p) => !(watched ?? []).includes(p) && apps && !apps.some((a) => a.packageName === p),
  );

  return (
    <Screen>
      <T sub size={14}>
        Paishe reads payment alerts only from these apps. Bank SMS are always read. WhatsApp: only payment alerts, never
        chats.
      </T>
      <Section title="Watched apps" />
      <Card style={{ padding: 0, overflow: 'hidden' }}>
        {(watched ?? []).length === 0 ? <T sub style={{ padding: 12 }}>None yet.</T> : null}
        {(watched ?? []).map((pkg) => (
          <ListRow
            key={pkg}
            title={label(pkg)}
            subtitle={pkg}
            right={<Btn title="Remove" small onPress={() => save((watched ?? []).filter((p) => p !== pkg))} />}
          />
        ))}
      </Card>
      {!adding ? (
        <Btn title="+ Add an app" primary onPress={() => setAdding(true)} />
      ) : (
        <View>
          <Section title="Pick an installed app" />
          <Field value={search} onChangeText={setSearch} placeholder="Search apps" />
          {apps === null ? <T sub>Loading apps…</T> : null}
          <Card style={{ padding: 0, overflow: 'hidden' }}>
            {candidates.slice(0, 80).map((a) => (
              <ListRow
                key={a.packageName}
                title={a.label}
                subtitle={a.packageName}
                onPress={() => {
                  save([...(watched ?? []), a.packageName]);
                  setAdding(false);
                  setSearch('');
                }}
              />
            ))}
          </Card>
          {notInstalledKnown.length ? (
            <>
              <Section title="Known payment apps (not installed)" />
              <Card style={{ padding: 0, overflow: 'hidden' }}>
                {notInstalledKnown.map((p) => (
                  <ListRow key={p} title={KNOWN_APPS[p]} subtitle={p} onPress={() => save([...(watched ?? []), p])} />
                ))}
              </Card>
            </>
          ) : null}
          <Btn title="Done" onPress={() => setAdding(false)} />
        </View>
      )}
    </Screen>
  );
}

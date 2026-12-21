import React, { useState } from 'react';

import { Btn, Card, Field, ListRow, Row, Screen, T } from '../components/ui';
import { getJsonSetting, setJsonSetting } from '../lib/db';
import { useData } from '../lib/useData';

export default function OwnNames() {
  const { data, reload } = useData(() => getJsonSetting<string[]>('own_names', []));
  const [name, setName] = useState('');

  async function save(list: string[]) {
    await setJsonSetting('own_names', [...new Set(list.map((n) => n.trim()).filter(Boolean))]);
    reload();
  }

  return (
    <Screen>
      <T sub size={14} style={{ marginBottom: 8 }}>
        Your name the way banks write it (for example &quot;ATHARVA M MANE&quot;). When you send money to one of these
        names, the popup suggests &quot;Self transfer / Card bill&quot;, which is left out of Spent and Earned.
      </T>
      <Row style={{ gap: 8 }}>
        <Field value={name} onChangeText={setName} placeholder="Name as on bank SMS" style={{ flex: 1 }} autoCapitalize="characters" />
      </Row>
      <Btn
        title="Add name"
        primary
        onPress={() => {
          if (!name.trim()) return;
          save([...(data ?? []), name]);
          setName('');
        }}
        style={{ marginBottom: 12 }}
      />
      <Card style={{ padding: 0, overflow: 'hidden' }}>
        {(data ?? []).length === 0 ? <T sub style={{ padding: 12 }}>No names yet.</T> : null}
        {(data ?? []).map((n) => (
          <ListRow key={n} title={n} right={<Btn title="Remove" small onPress={() => save((data ?? []).filter((x) => x !== n))} />} />
        ))}
      </Card>
    </Screen>
  );
}

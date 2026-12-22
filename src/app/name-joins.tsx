import React, { useState } from 'react';

import { Btn, Card, Chip, Chips, Row, Screen, Section, T } from '../components/ui';
import { q } from '../lib/db';
import PaisheNative, { JoinName } from '../lib/native';
import { useData } from '../lib/useData';

function Suggestion({ names, onDone }: { names: JoinName[]; onDone: () => void }) {
  const [main, setMain] = useState(names[0].key);
  const [open, setOpen] = useState(false);
  const mainName = names.find((x) => x.key === main)?.name ?? names[0].name;
  return (
    <Card>
      <T bold>Same shop?</T>
      {names.map((x) => (
        <T key={x.key} size={14}>
          • {x.name} ({x.count})
        </T>
      ))}
      {!open ? (
        <Row style={{ gap: 8, marginTop: 8 }}>
          <Btn title="Yes, join" small primary onPress={() => setOpen(true)} />
          <Btn
            title="No, keep apart"
            small
            onPress={() => PaisheNative.dismissJoin(names.map((x) => x.key)).then(onDone)}
          />
        </Row>
      ) : (
        <>
          <T sub size={13} style={{ marginTop: 8, marginBottom: 4 }}>
            Show them as:
          </T>
          <Chips>
            {names.map((x) => (
              <Chip key={x.key} label={x.name} selected={main === x.key} onPress={() => setMain(x.key)} />
            ))}
          </Chips>
          <Row style={{ gap: 8 }}>
            <Btn
              title={`Join as ${mainName}`}
              small
              primary
              onPress={() => PaisheNative.joinNames(names.map((x) => x.key), main, mainName).then(onDone)}
            />
            <Btn title="Cancel" small onPress={() => setOpen(false)} />
          </Row>
        </>
      )}
    </Card>
  );
}

/** Names that look like the same shop. Only joined when you confirm. Un-join any time. */
export default function NameJoins() {
  const { data, reload } = useData(async () => {
    const [sugg, joined] = await Promise.all([
      PaisheNative.joinSuggestions(),
      q<{ group_key: string; group_name: string; members: string; n: number }>(
        `SELECT j.group_key, MAX(j.group_name) AS group_name, GROUP_CONCAT(j.member_key, ', ') AS members, COUNT(*) AS n
         FROM name_joins j GROUP BY j.group_key ORDER BY group_name`,
      ),
    ]);
    return { sugg, joined };
  });

  return (
    <Screen>
      <T sub size={14} style={{ marginBottom: 8 }}>
        Paishe never joins names by itself. Joined names count as one name in Insights and share one category rule.
      </T>
      <Section title="Suggestions" />
      {data && data.sugg.length === 0 ? <T sub>No suggestions right now.</T> : null}
      {(data?.sugg ?? []).map((g) => (
        <Suggestion key={g.map((x) => x.key).join('|')} names={g} onDone={reload} />
      ))}
      <Section title="Joined names" />
      {data && data.joined.length === 0 ? <T sub>Nothing joined yet.</T> : null}
      {(data?.joined ?? []).map((g) => (
        <Card key={g.group_key}>
          <T bold>{g.group_name}</T>
          <T sub size={13}>{g.members}</T>
          <Btn title="Un-join" small style={{ marginTop: 8, alignSelf: 'flex-start' }} onPress={() => PaisheNative.unjoinNames(g.group_key).then(reload)} />
        </Card>
      ))}
    </Screen>
  );
}

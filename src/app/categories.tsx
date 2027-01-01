import React, { useState } from 'react';
import { Alert, View } from 'react-native';

import { Btn, Card, Chip, Chips, Field, Row, Screen, T } from '../components/ui';
import { batch, Cat, categories, q1, run } from '../lib/db';
import PaisheNative from '../lib/native';
import { useTheme } from '../lib/theme';
import { useData } from '../lib/useData';

function Item({ cat, list, onDone }: { cat: Cat; list: Cat[]; onDone: () => void }) {
  const { c } = useTheme();
  const [editing, setEditing] = useState(false);
  const [name, setName] = useState(cat.name);
  const i = list.findIndex((x) => x.id === cat.id);

  async function move(d: -1 | 1) {
    const j = i + d;
    if (j < 0 || j >= list.length) return;
    const order = [...list];
    [order[i], order[j]] = [order[j], order[i]];
    await batch(order.map((x, k) => ({ sql: 'UPDATE categories SET sort_order=? WHERE id=?', args: [k, x.id] })));
    onDone();
  }

  async function rename() {
    const n = name.trim();
    if (!n) return;
    const clash = await q1('SELECT id FROM categories WHERE kind=? AND name=? COLLATE NOCASE AND id<>?', [cat.kind, n, cat.id]);
    if (clash) return Alert.alert('That name already exists');
    await run('UPDATE categories SET name=? WHERE id=?', [n, cat.id]);
    setEditing(false);
    onDone();
  }

  function remove() {
    // without it, the money he moved between his own accounts would count as spent from then on
    if (cat.skip_totals) {
      return Alert.alert(`"${cat.name}" can't be deleted`, 'Paishe uses it to leave your own transfers and card bills out of Spent and Earned. You can rename it.');
    }
    Alert.alert(`Delete "${cat.name}"?`, 'Payments that use it will have no category (they keep everything else).', [
      { text: 'Cancel', style: 'cancel' },
      {
        text: 'Delete',
        style: 'destructive',
        onPress: async () => {
          await batch([
            { sql: 'UPDATE transactions SET category_id=NULL, category_by=NULL WHERE category_id=?', args: [cat.id] },
            { sql: 'DELETE FROM name_rules WHERE category_id=?', args: [cat.id] },
            { sql: 'DELETE FROM categories WHERE id=?', args: [cat.id] },
          ]);
          await PaisheNative.refresh();
          onDone();
        },
      },
    ]);
  }

  return (
    <Card style={{ paddingVertical: 8 }}>
      {editing ? (
        <>
          <Field value={name} onChangeText={setName} autoFocus />
          <Row style={{ gap: 8 }}>
            <Btn title="Save" small primary onPress={rename} />
            <Btn title="Cancel" small onPress={() => setEditing(false)} />
          </Row>
        </>
      ) : (
        <Row>
          <View style={{ flex: 1 }}>
            <T>{cat.name}</T>
            {cat.skip_totals ? <T sub size={12}>Left out of totals</T> : null}
          </View>
          <Btn title="↑" small onPress={() => move(-1)} disabled={i === 0} style={{ marginLeft: 4 }} />
          <Btn title="↓" small onPress={() => move(1)} disabled={i === list.length - 1} style={{ marginLeft: 4 }} />
          <Btn title="Rename" small onPress={() => setEditing(true)} style={{ marginLeft: 4 }} />
          <Btn title="✕" small onPress={remove} style={{ marginLeft: 4, backgroundColor: c.chip }} />
        </Row>
      )}
    </Card>
  );
}

export default function Categories() {
  const [kind, setKind] = useState<'CATEGORY' | 'SOURCE'>('CATEGORY');
  const [name, setName] = useState('');
  const { data, reload } = useData(() => categories(kind), [kind]);

  async function add() {
    const n = name.trim();
    if (!n) return;
    const clash = await q1('SELECT id FROM categories WHERE kind=? AND name=? COLLATE NOCASE', [kind, n]);
    if (clash) return Alert.alert('That name already exists');
    await run(
      'INSERT INTO categories(kind,name,sort_order,skip_totals) VALUES(?,?,(SELECT COALESCE(MAX(sort_order),0)+1 FROM categories WHERE kind=?),0)',
      [kind, n, kind],
    );
    setName('');
    reload();
  }

  return (
    <Screen>
      <Chips>
        <Chip label="Categories (money out)" selected={kind === 'CATEGORY'} onPress={() => setKind('CATEGORY')} />
        <Chip label="Sources (money in)" selected={kind === 'SOURCE'} onPress={() => setKind('SOURCE')} />
      </Chips>
      <Row style={{ gap: 8 }}>
        <View style={{ flex: 1 }}>
          <Field value={name} onChangeText={setName} placeholder={kind === 'CATEGORY' ? 'New category' : 'New source'} />
        </View>
        <Btn title="Add" primary small onPress={add} style={{ marginBottom: 8 }} />
      </Row>
      {(data ?? []).map((cat) => (
        <Item key={cat.id} cat={cat} list={data ?? []} onDone={reload} />
      ))}
    </Screen>
  );
}

import { router } from 'expo-router';
import React, { useState } from 'react';
import { ToastAndroid } from 'react-native';

import { Btn, Card, Chip, Chips, Row, Screen, T } from '../components/ui';
import { Cat, categories, q } from '../lib/db';
import { formatMoney } from '../lib/money';
import PaisheNative from '../lib/native';
import { useData } from '../lib/useData';

/** Names shown before "Show more". */
const PAGE = 100;

type NameRow = { k: string; name: string; kind: 'CATEGORY' | 'SOURCE'; n: number; total: number };

function NameCard({ r, cats, onDone }: { r: NameRow; cats: Cat[]; onDone: () => void }) {
  const [open, setOpen] = useState(false);
  const debit = r.kind === 'CATEGORY';
  async function pick(catId: number | null, skip: boolean) {
    const changed = await PaisheNative.nameRule(r.k, r.kind, catId, skip);
    if (!skip) ToastAndroid.show(`Filled ${changed} payments`, ToastAndroid.SHORT);
    onDone();
  }
  return (
    <Card>
      <Row>
        <T bold style={{ flex: 1 }} numberOfLines={1}>
          {r.name}
        </T>
        <T bold>{formatMoney(r.total)}</T>
      </Row>
      <T sub size={13}>
        {debit ? 'Paid to' : 'Money from'} · {r.n} payment{r.n === 1 ? '' : 's'}
      </T>
      {!open ? (
        <Btn title={debit ? 'Pick category' : 'Pick source'} small style={{ marginTop: 8, alignSelf: 'flex-start' }} onPress={() => setOpen(true)} />
      ) : (
        <>
          <T sub size={13} style={{ marginTop: 8, marginBottom: 4 }}>
            Fills all {r.n} payments of this name (not the ones you set by hand), and next time the popup comes with it picked.
          </T>
          <Chips>
            {cats.map((c) => (
              <Chip key={c.id} label={c.name} onPress={() => pick(c.id, false)} />
            ))}
          </Chips>
          <Row style={{ gap: 8, marginTop: 4, flexWrap: 'wrap' }}>
            <Btn
              title="Choose per payment"
              small
              onPress={() =>
                router.push({ pathname: '/insights-list', params: { view: 'name', key: r.k, title: r.name, all: '1' } })
              }
            />
            <Btn title="Skip this name" small onPress={() => pick(null, true)} />
            <Btn title="Close" small onPress={() => setOpen(false)} />
          </Row>
        </>
      )}
    </Card>
  );
}

/** "Category once per name": names with payments that have no category yet, biggest total first. */
export default function NameCategories() {
  const [shown, setShown] = useState(PAGE);
  const { data, reload } = useData(async () => {
    const [rows, skipped, cats, srcs] = await Promise.all([
      q<NameRow>(
        `SELECT COALESCE(j.group_key, t.name_key) AS k,
                COALESCE(MAX(j.group_name), MAX(t.merchant)) AS name,
                CASE WHEN t.type='DEBIT' THEN 'CATEGORY' ELSE 'SOURCE' END AS kind,
                COUNT(*) AS n, SUM(t.amount_paise) AS total
         FROM payments t LEFT JOIN name_joins j ON j.member_key = t.name_key
         WHERE t.category_id IS NULL AND t.name_key IS NOT NULL AND t.held=0
         GROUP BY k, kind
         ORDER BY total DESC`,
      ),
      q<{ name_key: string; kind: string }>('SELECT name_key, kind FROM name_rules WHERE skip=1'),
      categories('CATEGORY'),
      categories('SOURCE'),
    ]);
    const skip = new Set(skipped.map((s) => `${s.kind}|${s.name_key}`));
    return { rows: rows.filter((r) => !skip.has(`${r.kind}|${r.k}`)), cats, srcs };
  });

  return (
    <Screen>
      <T sub size={14} style={{ marginBottom: 8 }}>
        Names whose payments have no category yet. Pick once per name.
      </T>
      {data && data.rows.length === 0 ? <T sub>All names have a category.</T> : null}
      {(data?.rows ?? []).slice(0, shown).map((r) => (
        <NameCard key={`${r.kind}|${r.k}`} r={r} cats={r.kind === 'CATEGORY' ? data!.cats : data!.srcs} onDone={reload} />
      ))}
      {data && data.rows.length > shown ? <Btn title={`Show more (${data.rows.length - shown} left)`} onPress={() => setShown(shown + PAGE)} /> : null}
    </Screen>
  );
}

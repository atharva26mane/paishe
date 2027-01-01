import React from 'react';

import { Screen, T } from '../components/ui';
import { loadUnclear, UnclearList } from '../components/Unclear';
import { useData } from '../lib/useData';

export default function UnrecognizedScreen() {
  const { data } = useData(loadUnclear);
  return (
    <Screen>
      <T sub size={14} style={{ marginBottom: 8 }}>
        Money messages Paishe wasn&apos;t sure about, grouped by format. One fix covers every message of that format.
      </T>
      {data && data.length === 0 ? <T sub>Nothing here.</T> : null}
      <UnclearList groups={data ?? []} />
    </Screen>
  );
}

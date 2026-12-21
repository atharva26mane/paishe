import React from 'react';

import { TxList } from '../components/TxList';
import { listTransactions } from '../lib/db';
import { useData } from '../lib/useData';

export default function Pending() {
  const { data } = useData(() => listTransactions({ pendingOnly: true }));
  return <TxList txs={data ?? []} empty="Nothing pending. All payments have details." />;
}

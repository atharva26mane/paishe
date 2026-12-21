import React from 'react';

import { TxList } from '../../components/TxList';
import { listTransactions } from '../../lib/db';
import { useData } from '../../lib/useData';

export default function Transactions() {
  const { data } = useData(() => listTransactions({ limit: 500 }));
  return <TxList txs={data ?? []} empty="No payments yet. Try Settings → Test tools." />;
}

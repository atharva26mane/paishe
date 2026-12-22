import { router } from 'expo-router';
import React from 'react';

import { answerJson, TxForm } from '../../components/TxForm';
import { Screen, T } from '../../components/ui';
import PaisheNative from '../../lib/native';

export default function NewTx() {
  return (
    <Screen>
      <T sub size={14} style={{ marginBottom: 6 }}>
        For cash or anything Paishe didn&apos;t catch. Saved as &quot;Cash/manual&quot;.
      </T>
      <TxForm
        submitLabel="Add payment"
        requireComplete={false}
        onSubmit={async (v) => {
          await PaisheNative.createManual(answerJson(v));
          router.back();
        }}
      />
    </Screen>
  );
}

import React, { useState } from 'react';

import { Btn, Card, Chip, Chips, Field, Screen, Section, T } from '../components/ui';
import PaisheNative, { SimulateResult } from '../lib/native';
import { useTheme } from '../lib/theme';

const SAMPLES: { label: string; kind: 'SMS' | 'NOTIFICATION'; text: string }[] = [
  {
    label: 'SBI debit',
    kind: 'SMS',
    text: 'Dear UPI user A/C X6337 debited by 45.00 on date 21Dec26 trf to HungerBox Refno 051484319274 If not u? call-1800111109 for other services-18001234-SBI.',
  },
  {
    label: 'ICICI debit',
    kind: 'SMS',
    text: 'ICICI Bank Acct XX497 debited for Rs 500.00 on 20-Dec-26; XXXX XXXX credited. UPI:493299602039. Call 18002662 for dispute. SMS BLOCK 497 to 9215676766.',
  },
  {
    label: 'ICICI credit',
    kind: 'SMS',
    text: 'Dear Customer, Acct XX497 is credited with Rs 750.00 on 20-Dec-26 from XXXX XXXX. UPI:493299602042-ICICI Bank.',
  },
  {
    label: 'SBI refund',
    kind: 'SMS',
    text: 'Dear Customer, Rs.300.00 reversed to your A/C X6337 on 20Dec26 for failed UPI txn Ref 493299602040 -SBI',
  },
  { label: 'OTP (ignored)', kind: 'SMS', text: '456789 is your OTP for SBI UPI registration. Do not share it with anyone -SBI' },
  {
    label: 'Will be debited (ignored)',
    kind: 'SMS',
    text: 'ICICI Bank Acct XX497 will be debited for Rs 299.00 on 25-Dec-26 towards JIOHOTSTAR. Call 18002662 for dispute.',
  },
  { label: 'GPay paid', kind: 'NOTIFICATION', text: 'Payment successful. Paid ₹45.00 to HungerBox. UPI transaction ID: 051484319274' },
  { label: 'PhonePe received', kind: 'NOTIFICATION', text: 'Received ₹250 from XXXX XXXX' },
];

export default function TestTools() {
  const { c } = useTheme();
  const [text, setText] = useState('');
  const [sender, setSender] = useState('');
  const [skipRepeat, setSkipRepeat] = useState(true);
  const [log, setLog] = useState<SimulateResult[]>([]);
  const [busy, setBusy] = useState(false);

  async function go(kind: 'SMS' | 'NOTIFICATION') {
    if (!text.trim()) return;
    setBusy(true);
    try {
      const s = sender.trim() || (kind === 'SMS' ? 'TEST-SMS' : 'com.google.android.apps.nbu.paisa.user');
      const r = await PaisheNative.simulate(text, kind, s, skipRepeat);
      setLog((l) => [r, ...l].slice(0, 10));
    } catch (e) {
      setLog((l) => [{ kind: 'error', txId: null, message: String(e) }, ...l]);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Screen>
      <T sub size={14}>
        Paste any SMS or app alert text. It runs the exact same steps as a real message: read it → check duplicates →
        save → popup → notification.
      </T>
      <Field
        label="Message text"
        value={text}
        onChangeText={setText}
        multiline
        style={{ minHeight: 110, textAlignVertical: 'top' }}
        placeholder="Paste SMS text here"
      />
      <Field label="Sender (optional)" value={sender} onChangeText={setSender} placeholder="e.g. AX-SBIUPI or app package" autoCapitalize="none" />
      <Chips>
        <Chip label={skipRepeat ? 'Treat as new message: ON' : 'Treat as new message: OFF'} selected={skipRepeat} onPress={() => setSkipRepeat(!skipRepeat)} />
      </Chips>
      <T sub size={12} style={{ marginBottom: 8 }}>
        ON = paste the same text again and it still counts. OFF = the same text twice is ignored (like real life).
      </T>
      <Btn title="Simulate SMS" primary onPress={() => go('SMS')} disabled={busy} style={{ marginBottom: 8 }} />
      <Btn title="Simulate UPI notification" onPress={() => go('NOTIFICATION')} disabled={busy} />

      {log.length ? <Section title="Results" /> : null}
      {log.map((r, i) => (
        <Card key={i}>
          <T bold color={r.kind === 'saved' ? c.credit : r.kind === 'error' ? c.danger : c.text}>{r.message}</T>
        </Card>
      ))}

      <Section title="Sample messages (tap to fill)" />
      <Chips>
        {SAMPLES.map((s) => (
          <Chip key={s.label} label={`${s.label} · ${s.kind === 'SMS' ? 'SMS' : 'app'}`} onPress={() => setText(s.text)} />
        ))}
      </Chips>
    </Screen>
  );
}

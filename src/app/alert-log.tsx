import { router } from 'expo-router';
import React, { useState } from 'react';
import { FlatList, Pressable, ToastAndroid, View } from 'react-native';

import { readLine } from '../components/Alerts';
import { Btn, T } from '../components/ui';
import { alertLog, AlertRow, decisionLabel, reasonLabel, sourceLabel } from '../lib/alerts';
import { dayLabel, time12, ymd } from '../lib/dates';
import { saveTextFile } from '../lib/files';
import PaisheNative from '../lib/native';
import { useTheme } from '../lib/theme';
import { useData } from '../lib/useData';

const PAGE = 100;

function LogRow({ a }: { a: AlertRow }) {
  const { c } = useTheme();
  const [open, setOpen] = useState(false);
  const reason = reasonLabel(a.reason);
  return (
    <Pressable
      accessibilityRole="button"
      onPress={() => setOpen(!open)}
      style={({ pressed }) => ({ backgroundColor: pressed ? c.chip : c.card, borderBottomWidth: 1, borderBottomColor: c.border, paddingHorizontal: 14, paddingVertical: 10 })}>
      <T sub size={12}>
        {dayLabel(a.received_at)}, {time12(a.received_at)} · {sourceLabel(a)}
      </T>
      <T size={13.5}>Read: {readLine(a)}</T>
      <T semi size={13.5}>{decisionLabel(a)}</T>
      {reason ? <T sub size={12.5}>Why: {reason}</T> : null}
      {open ? (
        <View style={{ marginTop: 6 }}>
          {a.raw_text ? <T mono size={12}>{a.raw_text}</T> : <T sub size={12}>No message text.</T>}
          {a.tx_id != null && !a.tx_deleted ? (
            <Btn title="Open the payment" small style={{ marginTop: 6, alignSelf: 'flex-start' }} onPress={() => router.push(`/tx/${a.tx_id}`)} />
          ) : null}
        </View>
      ) : null}
    </Pressable>
  );
}

/** Settings → Alert log. Read from the alerts kept on the phone; nothing here leaves it unless he exports it. */
export default function AlertLog() {
  const { c } = useTheme();
  const [limit, setLimit] = useState(PAGE);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState('');
  const { data, error } = useData(() => alertLog(limit), [limit]);

  async function save() {
    setErr('');
    setBusy(true);
    try {
      const text = await PaisheNative.exportAlertLog();
      if (await saveTextFile(`paishe-alert-log-${ymd(new Date())}.txt`, 'text/plain', text)) ToastAndroid.show('Alert log saved', ToastAndroid.SHORT);
    } catch (e) {
      setErr(`Could not save it: ${String(e instanceof Error ? e.message : e)}`);
    } finally {
      setBusy(false);
    }
  }

  return (
    <FlatList
      style={{ flex: 1, backgroundColor: c.bg }}
      data={data ?? []}
      keyExtractor={(a) => String(a.id)}
      renderItem={({ item }) => <LogRow a={item} />}
      onEndReachedThreshold={0.5}
      onEndReached={() => {
        if (data && data.length >= limit) setLimit(limit + PAGE);
      }}
      contentContainerStyle={{ paddingBottom: 48 }}
      ListHeaderComponent={
        <View style={{ padding: 14 }}>
          <T sub size={13.5}>
            Every alert Paishe got, newest first: when, from where, what it read, what it did and why. Kept on this phone only. SMS from
            phone numbers are personal chats, so those are never kept. Tap one to see the message.
          </T>
          <Btn title={busy ? 'Saving…' : 'Export without names and numbers'} disabled={busy} onPress={save} style={{ marginTop: 10 }} />
          <T sub size={12} style={{ marginTop: 4 }}>
            Saves a text file in a folder you pick. Names, account digits and ref numbers are hidden in it. Amounts and times stay.
          </T>
          {err || error ? <T color={c.danger} style={{ marginTop: 6 }}>{err || error}</T> : null}
        </View>
      }
      ListEmptyComponent={data ? <T sub style={{ padding: 14 }}>No alerts yet.</T> : undefined}
    />
  );
}

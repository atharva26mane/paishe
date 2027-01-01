import * as Clipboard from 'expo-clipboard';
import { router } from 'expo-router';
import React, { useMemo, useState } from 'react';
import { Pressable, View } from 'react-native';

import { Bars } from '../components/Bars';
import { Btn, Card, Field, Row, Screen, Section, T } from '../components/ui';
import { parseReply, ParsedReport, sameName } from '../lib/ai';
import { batch, Cat, categories, getSetting, ListTx, txsByIds } from '../lib/db';
import { formatMoney } from '../lib/money';
import PaisheNative from '../lib/native';
import { useTheme } from '../lib/theme';

/** "CATEGORY|Food | Office" -> its two parts (the name may have | in it). */
function splitKey(key: string): [string, string] {
  const i = key.indexOf('|');
  return [key.slice(0, i), key.slice(i + 1)];
}

type Change = { tx: ListTx; newName: string; target: Cat | null; newKind: 'CATEGORY' | 'SOURCE'; ticked: boolean };

export default function AiPaste() {
  const { c } = useTheme();
  const [text, setText] = useState('');
  const [rep, setRep] = useState<ParsedReport | null>(null);
  const [changes, setChanges] = useState<Change[]>([]);
  const [warnings, setWarnings] = useState<string[]>([]);
  const [newCats, setNewCats] = useState<Record<string, boolean>>({}); // key kind|name -> add?
  const [showChanges, setShowChanges] = useState(false);
  const [err, setErr] = useState('');
  const [busy, setBusy] = useState(false);

  const looksLikeCopy = useMemo(() => /REPLY FORMAT \(copy exactly/i.test(text), [text]);

  async function read(input: string) {
    setErr('');
    setRep(null);
    if (/REPLY FORMAT \(copy exactly/i.test(input)) return setErr("This is Paishe's copy for the AI, not the AI's reply. Paste the reply instead.");
    const r = parseReply(input);
    if (!r.found) return setErr('No "PAISHE-REPORT v1" found. Copy the AI\'s whole reply and try again.');
    const [cats, srcs] = await Promise.all([categories('CATEGORY'), categories('SOURCE')]);
    const warn: string[] = [];
    // after a restore the same number can be another payment
    const [copied, restored] = await Promise.all([getSetting('ai_copied_at'), getSetting('restored_at')]);
    if (r.tx.length && Number(restored ?? 0) > Number(copied ?? 0)) {
      warn.push('You restored a backup after making the copy this reply belongs to, so its category changes are left out. Use "Copy for AI" again.');
      r.tx = [];
    }
    const txs = await txsByIds([...new Set(r.tx.map((t) => t.id))]);
    const list: Change[] = [];
    const unknown: Record<string, boolean> = {};
    for (const line of r.tx) {
      const tx = txs.find((t) => t.id === line.id);
      if (!tx) {
        warn.push(`T${line.id} is not one of your payments (or was deleted or joined into another), skipped`);
        continue;
      }
      const kind = tx.type === 'DEBIT' ? 'CATEGORY' : 'SOURCE';
      const pool = kind === 'CATEGORY' ? cats : srcs;
      const target = pool.find((x) => sameName(x.name, line.label)) ?? null;
      if (!target) {
        const other = (kind === 'CATEGORY' ? srcs : cats).some((x) => sameName(x.name, line.label));
        warn.push(
          other
            ? `T${line.id}: "${line.label}" is a ${kind === 'CATEGORY' ? 'source' : 'category'}, not a ${kind === 'CATEGORY' ? 'debit category' : 'credit source'}`
            : `T${line.id}: "${line.label}" is not in your ${kind === 'CATEGORY' ? 'categories' : 'sources'}`,
        );
        if (!other) unknown[`${kind}|${line.label.trim()}`] = false;
        list.push({ tx, newName: line.label.trim(), target: null, newKind: kind, ticked: false });
        continue;
      }
      if (target.id === tx.category_id) continue;
      list.push({ tx, newName: target.name, target, newKind: kind, ticked: true });
    }
    setRep(r);
    setChanges(list);
    setWarnings(warn);
    setNewCats(unknown);
  }

  async function apply() {
    if (!rep) return;
    setBusy(true);
    try {
      const stmts: { sql: string; args: unknown[] }[] = [];
      // add new categories the user said yes to
      for (const [key, yes] of Object.entries(newCats)) {
        if (!yes) continue;
        const [kind, name] = splitKey(key);
        stmts.push({
          sql: 'INSERT OR IGNORE INTO categories(kind,name,sort_order,skip_totals) VALUES(?,?,(SELECT COALESCE(MAX(sort_order),0)+1 FROM categories WHERE kind=?),0)',
          args: [kind, name, kind],
        });
      }
      await batch(stmts);
      const [cats, srcs] = await Promise.all([categories('CATEGORY'), categories('SOURCE')]);
      const updates: { sql: string; args: unknown[] }[] = [];
      let applied = 0;
      for (const ch of changes) {
        let target = ch.target;
        if (!target) {
          if (!newCats[`${ch.newKind}|${ch.newName}`]) continue;
          target = (ch.newKind === 'CATEGORY' ? cats : srcs).find((x) => sameName(x.name, ch.newName)) ?? null;
        } else if (!ch.ticked) continue;
        if (!target) continue;
        // Pending stays Pending only if Need/Want is still missing (debits).
        const complete = ch.tx.type === 'DEBIT' ? !!ch.tx.need_want || !!target.skip_totals : true;
        updates.push({
          sql: "UPDATE transactions SET category_id=?, status=?, updated_at=?, category_by='AI' WHERE id=? AND deleted_at IS NULL AND merged_into IS NULL",
          args: [target.id, complete ? 'DONE' : ch.tx.status === 'IMPORTED' ? 'IMPORTED' : 'PENDING', Date.now(), ch.tx.id],
        });
        applied++;
      }
      updates.push({
        sql: 'INSERT INTO reports(period_from,period_to,pasted_at,raw_text,data_json) VALUES(?,?,?,?,?)',
        args: [
          rep.period?.from ?? null,
          rep.period?.to ?? null,
          Date.now(),
          text,
          JSON.stringify({
            totals: rep.totals,
            cats: rep.cats,
            tips: rep.tips,
            owed: rep.owed,
            iowe: rep.iowe,
            applied,
            warnings,
            unreadable: rep.unreadable,
          }),
        ],
      });
      await batch(updates);
      await PaisheNative.refresh();
      router.replace('/(tabs)/reports');
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  }

  const tickedCount = changes.filter((x) => (x.target ? x.ticked : newCats[`${x.newKind}|${x.newName}`])).length;
  const maxCat = Math.max(1, ...(rep?.cats ?? []).map((x) => x.amount));

  return (
    <Screen>
      {!rep ? (
        <>
          <Btn
            title="Paste from clipboard"
            primary
            onPress={async () => {
              const t = await Clipboard.getStringAsync();
              setText(t);
              read(t);
            }}
            style={{ marginBottom: 10 }}
          />
          <Field label="…or paste here" value={text} onChangeText={setText} multiline style={{ minHeight: 160, textAlignVertical: 'top' }} />
          {looksLikeCopy ? <T color={c.danger}>This is Paishe&apos;s copy for the AI, not the AI&apos;s reply.</T> : null}
          {err ? <T color={c.danger} style={{ marginBottom: 8 }}>{err}</T> : null}
          <Btn title="Read reply" onPress={() => read(text)} />
        </>
      ) : (
        <>
          <Card>
            <T bold>Report {rep.period ? `${rep.period.from} to ${rep.period.to}` : ''}</T>
            <T>Spent: {rep.totals.spent != null ? formatMoney(rep.totals.spent) : '—'}</T>
            <T>Earned: {rep.totals.earned != null ? formatMoney(rep.totals.earned) : '—'}</T>
            <T>Refunds: {rep.totals.refunds != null ? formatMoney(rep.totals.refunds) : '—'}</T>
            <T bold>Kept: {rep.totals.kept != null ? formatMoney(rep.totals.kept) : '—'}</T>
          </Card>
          {rep.cats.length ? (
            <>
              <Section title="By category" />
              <Card>
                <Bars items={rep.cats.map((x) => ({ label: x.name, value: x.amount }))} max={maxCat} />
              </Card>
            </>
          ) : null}
          {rep.tips.length ? (
            <>
              <Section title="Tips" />
              <Card>
                {rep.tips.map((t, i) => (
                  <T key={i} style={{ marginBottom: 4 }}>• {t}</T>
                ))}
              </Card>
            </>
          ) : null}
          {rep.owed.length || rep.iowe.length ? (
            <>
              <Section title="Money owed (AI's view)" />
              <Card>
                {rep.owed.map((o, i) => (
                  <T key={`o${i}`}>{o.friend} owes you {formatMoney(o.amount)}</T>
                ))}
                {rep.iowe.map((o, i) => (
                  <T key={`i${i}`}>You owe {o.friend} {formatMoney(o.amount)}</T>
                ))}
              </Card>
            </>
          ) : null}

          <Section title="Category changes" />
          <Card>
            <Pressable onPress={() => setShowChanges(!showChanges)}>
              <T bold>
                Category changes: {changes.filter((x) => x.target).length} transactions {showChanges ? '▲' : '▼'}
              </T>
            </Pressable>
            {showChanges
              ? changes
                  .filter((x) => x.target)
                  .map((ch) => (
                    <Pressable
                      key={ch.tx.id}
                      onPress={() => setChanges((list) => list.map((x) => (x === ch ? { ...x, ticked: !x.ticked } : x)))}
                      style={{ flexDirection: 'row', paddingVertical: 6 }}>
                      <T size={18} style={{ marginRight: 8 }}>{ch.ticked ? '☑' : '☐'}</T>
                      <View style={{ flex: 1 }}>
                        <T size={14}>
                          T{ch.tx.id} {ch.tx.merchant ?? ''} {formatMoney(ch.tx.amount_paise)}
                        </T>
                        <T sub size={13}>
                          {ch.tx.category_name ?? '(none)'} → {ch.newName}
                        </T>
                      </View>
                    </Pressable>
                  ))
              : null}
          </Card>

          {Object.keys(newCats).length ? (
            <>
              <Section title="Names not in your list" />
              {Object.keys(newCats).map((key) => {
                const [kind, name] = splitKey(key);
                const yes = newCats[key];
                return (
                  <Card key={key}>
                    <T>
                      &quot;{name}&quot; ({kind === 'CATEGORY' ? 'category' : 'source'})
                    </T>
                    <Row style={{ gap: 8, marginTop: 6 }}>
                      <Btn title={yes ? '✓ Add as new' : 'Add as new'} small primary={yes} onPress={() => setNewCats({ ...newCats, [key]: true })} />
                      <Btn title={!yes ? '✓ Skip' : 'Skip'} small onPress={() => setNewCats({ ...newCats, [key]: false })} />
                    </Row>
                  </Card>
                );
              })}
            </>
          ) : null}

          {warnings.length ? (
            <>
              <Section title="Warnings" />
              <Card>
                {warnings.map((w, i) => (
                  <T key={i} size={13} color={c.warnText} style={{ backgroundColor: c.warnBg, padding: 4, marginBottom: 2 }}>
                    {w}
                  </T>
                ))}
              </Card>
            </>
          ) : null}
          {rep.unreadable.length ? (
            <>
              <Section title="Couldn't read these lines" />
              <Card>
                {rep.unreadable.map((l, i) => (
                  <T key={i} size={13} sub>
                    {l}
                  </T>
                ))}
              </Card>
            </>
          ) : null}

          {err ? <T color={c.danger}>{err}</T> : null}
          <Btn title={`Apply (${tickedCount} changes)`} primary onPress={apply} disabled={busy} style={{ marginTop: 6 }} />
          <Btn title="Start over" onPress={() => setRep(null)} style={{ marginTop: 8 }} />
        </>
      )}
    </Screen>
  );
}

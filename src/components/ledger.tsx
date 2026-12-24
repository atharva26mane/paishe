import React, { createContext, useContext, useRef } from 'react';
import { Pressable, StyleProp, Text, TextInput, TextInputProps, View, ViewStyle } from 'react-native';

import { Fonts, useTheme } from '../lib/theme';
import { T } from './ui';

/** Passbook building blocks (design A): ruled boxes, rows, stamps and underline tabs. */

export function Ledger({ children, accentTop, style }: { children: React.ReactNode; accentTop?: boolean; style?: StyleProp<ViewStyle> }) {
  const { c } = useTheme();
  return (
    <View
      style={[
        { backgroundColor: c.card, borderWidth: 1, borderColor: c.border, borderRadius: 4, marginBottom: 10, overflow: 'hidden' },
        accentTop ? { borderTopWidth: 4, borderTopColor: c.accent } : null,
        style,
      ]}>
      {children}
    </View>
  );
}

/** "Spent ........ ₹18,420" */
export function LeaderRow({ label, value, color }: { label: string; value: string; color?: string }) {
  const { c } = useTheme();
  return (
    <View style={{ flexDirection: 'row', alignItems: 'center', minHeight: 28 }}>
      <T sub>{label}</T>
      <Text numberOfLines={1} ellipsizeMode="clip" style={{ flex: 1, marginHorizontal: 8, color: c.border, letterSpacing: 2, fontSize: 12 }}>
        {'·'.repeat(80)}
      </Text>
      <T mono semi size={17} color={color}>
        {value}
      </T>
    </View>
  );
}

/** A label and its value on one ruled line (receipts and tables). */
export function RuleRow({ label, value, color, strong, last }: { label: string; value: string; color?: string; strong?: boolean; last?: boolean }) {
  const { c } = useTheme();
  return (
    <View
      style={{
        flexDirection: 'row',
        alignItems: 'center',
        minHeight: 32,
        borderBottomWidth: last ? 0 : 1,
        borderBottomColor: c.border,
        borderStyle: 'dashed',
      }}>
      <T bold={strong} style={{ flex: 1, marginRight: 8 }}>
        {label}
      </T>
      <T mono semi color={color}>
        {value}
      </T>
    </View>
  );
}

/** Lets a tap anywhere on a form row (label included) start typing in the row's input. */
type Input = React.ComponentRef<typeof TextInput>;
const RowInputRef = createContext<React.RefObject<Input | null> | null>(null);

/** One ledger line of a form: label on the left, the value or an input on the right. */
export function FormRow({ label, children, onPress, last }: { label: string; children: React.ReactNode; onPress?: () => void; last?: boolean }) {
  const { c } = useTheme();
  const input = useRef<Input>(null);
  return (
    <Pressable
      // a row with an input is not one button: screen readers go to the input itself
      accessible={!!onPress}
      onPress={onPress ?? (() => input.current?.focus())}
      style={({ pressed }) => ({
        flexDirection: 'row',
        alignItems: 'center',
        minHeight: 50,
        paddingHorizontal: 12,
        borderBottomWidth: last ? 0 : 1,
        borderBottomColor: c.border,
        backgroundColor: pressed && onPress ? c.chip : 'transparent',
      })}>
      <T sub size={13} style={{ width: 92 }}>
        {label}
      </T>
      <View style={{ flex: 1 }}>
        <RowInputRef.Provider value={input}>{children}</RowInputRef.Provider>
      </View>
    </Pressable>
  );
}

/** Text input that sits inside a FormRow without its own box. */
export function RowInput({ mono, style, ...rest }: TextInputProps & { mono?: boolean }) {
  const { c } = useTheme();
  const ref = useContext(RowInputRef);
  return (
    <TextInput
      ref={ref}
      placeholderTextColor={c.sub}
      {...rest}
      // as tall as the row, so a tap just above or below the text still lands
      style={[{ color: c.text, fontSize: 15, padding: 0, minHeight: 48, fontFamily: mono ? Fonts.monoSemi : Fonts.semi }, style]}
    />
  );
}

/** Two big NEED / WANT stamps: the chosen one is inked, the other is dashed. */
export function NeedWantStamps({ value, onChange }: { value: 'NEED' | 'WANT' | null; onChange: (v: 'NEED' | 'WANT' | null) => void }) {
  const { c } = useTheme();
  return (
    <View style={{ flexDirection: 'row', gap: 8, marginBottom: 8 }}>
      {(['NEED', 'WANT'] as const).map((v) => {
        const on = value === v;
        return (
          <Pressable
            key={v}
            accessibilityRole="button"
            accessibilityState={{ selected: on }}
            onPress={() => onChange(on ? null : v)}
            style={({ pressed }) => ({
              opacity: pressed ? 0.6 : 1,
              flex: 1,
              minHeight: 48,
              alignItems: 'center',
              justifyContent: 'center',
              borderRadius: 4,
              borderWidth: 2,
              borderStyle: on ? 'solid' : 'dashed',
              borderColor: on ? c.accent : c.sub,
              backgroundColor: on ? c.accent : 'transparent',
            })}>
            <Text style={{ color: on ? c.onAccent : c.text, fontFamily: Fonts.bold, fontSize: 15, letterSpacing: 1 }}>
              {v === 'NEED' ? 'NEED' : 'WANT'}
            </Text>
          </Pressable>
        );
      })}
    </View>
  );
}

/** Tabs with an underline under the chosen one. */
export function UnderlineTabs<K extends string>({ tabs, value, onChange }: { tabs: { key: K; label: string }[]; value: K; onChange: (k: K) => void }) {
  const { c } = useTheme();
  return (
    <View style={{ flexDirection: 'row', marginBottom: 10 }}>
      {tabs.map((t) => {
        const on = t.key === value;
        return (
          <Pressable
            key={t.key}
            accessibilityRole="tab"
            accessibilityState={{ selected: on }}
            onPress={() => onChange(t.key)}
            style={({ pressed }) => ({
              opacity: pressed ? 0.6 : 1,
              flex: 1,
              minHeight: 42,
              alignItems: 'center',
              justifyContent: 'center',
              borderBottomWidth: 2,
              borderBottomColor: on ? c.accent : c.border,
            })}>
            <T size={13} bold={on} sub={!on} numberOfLines={1}>
              {t.label}
            </T>
          </Pressable>
        );
      })}
    </View>
  );
}

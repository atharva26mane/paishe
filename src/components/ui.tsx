import React from 'react';
import {
  Pressable,
  ScrollView,
  StyleProp,
  Text,
  TextInput,
  TextInputProps,
  TextStyle,
  View,
  ViewStyle,
} from 'react-native';

import { Fonts, useTheme } from '../lib/theme';

export function Screen({ children, scroll = true }: { children: React.ReactNode; scroll?: boolean }) {
  const { c } = useTheme();
  if (!scroll) return <View style={{ flex: 1, backgroundColor: c.bg, padding: 12 }}>{children}</View>;
  return (
    <ScrollView
      style={{ flex: 1, backgroundColor: c.bg }}
      contentContainerStyle={{ padding: 12, paddingBottom: 48 }}
      keyboardShouldPersistTaps="handled">
      {children}
    </ScrollView>
  );
}

export function Card({ children, style }: { children: React.ReactNode; style?: StyleProp<ViewStyle> }) {
  const { c } = useTheme();
  return (
    <View
      style={[
        { backgroundColor: c.card, borderRadius: 4, padding: 12, marginBottom: 10, borderWidth: 1, borderColor: c.border },
        style,
      ]}>
      {children}
    </View>
  );
}

export function T({
  children,
  size = 15,
  bold,
  semi,
  mono,
  sub,
  color,
  style,
  numberOfLines,
}: {
  children: React.ReactNode;
  size?: number;
  bold?: boolean;
  semi?: boolean;
  /** figures: amounts, dates, times */
  mono?: boolean;
  sub?: boolean;
  color?: string;
  style?: StyleProp<TextStyle>;
  numberOfLines?: number;
}) {
  const { c } = useTheme();
  return (
    <Text
      numberOfLines={numberOfLines}
      style={[
        {
          fontSize: size,
          color: color ?? (sub ? c.sub : c.text),
          fontFamily: mono ? (bold || semi ? Fonts.monoSemi : Fonts.mono) : bold ? Fonts.bold : semi ? Fonts.semi : Fonts.regular,
        },
        style,
      ]}>
      {children}
    </Text>
  );
}

export function Btn({
  title,
  onPress,
  primary,
  danger,
  disabled,
  small,
  style,
}: {
  title: string;
  onPress: () => void;
  primary?: boolean;
  danger?: boolean;
  disabled?: boolean;
  small?: boolean;
  style?: StyleProp<ViewStyle>;
}) {
  const { c } = useTheme();
  const bg = primary ? c.accent : danger ? c.danger : c.chip;
  const fg = primary ? c.onAccent : danger ? '#FFFFFF' : c.text;
  return (
    <Pressable
      accessibilityRole="button"
      disabled={disabled}
      onPress={onPress}
      style={({ pressed }) => [
        {
          backgroundColor: bg,
          opacity: disabled ? 0.5 : pressed ? 0.8 : 1,
          paddingVertical: small ? 7 : 12,
          paddingHorizontal: small ? 12 : 16,
          minHeight: small ? 36 : 48,
          borderRadius: 4,
          alignItems: 'center',
          justifyContent: 'center',
        },
        style,
      ]}>
      <Text style={{ color: fg, fontFamily: Fonts.bold, fontSize: small ? 14 : 15 }}>{title}</Text>
    </Pressable>
  );
}

export function Chip({ label, selected, onPress }: { label: string; selected?: boolean; onPress: () => void }) {
  const { c } = useTheme();
  return (
    <Pressable
      onPress={onPress}
      style={({ pressed }) => ({
        opacity: pressed ? 0.6 : 1,
        backgroundColor: selected ? c.accent : c.chip,
        minHeight: 40,
        justifyContent: 'center',
        paddingVertical: 7,
        paddingHorizontal: 12,
        borderRadius: 4,
        marginRight: 6,
        marginBottom: 6,
      })}>
      <Text style={{ color: selected ? c.onAccent : c.text, fontFamily: Fonts.semi, fontSize: 13 }}>{label}</Text>
    </Pressable>
  );
}

export function Chips({ children }: { children: React.ReactNode }) {
  return <View style={{ flexDirection: 'row', flexWrap: 'wrap' }}>{children}</View>;
}

export function Field(props: TextInputProps & { label?: string }) {
  const { c } = useTheme();
  const { label, style, ...rest } = props;
  return (
    <View style={{ marginBottom: 8 }}>
      {label ? <T sub size={13} style={{ marginBottom: 4 }}>{label}</T> : null}
      <TextInput
        placeholderTextColor={c.sub}
        {...rest}
        style={[
          {
            borderWidth: 1,
            borderColor: c.border,
            backgroundColor: c.field,
            color: c.text,
            borderRadius: 4,
            paddingHorizontal: 10,
            paddingVertical: 8,
            fontSize: 15,
            fontFamily: Fonts.regular,
          },
          style,
        ]}
      />
    </View>
  );
}

export function Row({ children, style }: { children: React.ReactNode; style?: StyleProp<ViewStyle> }) {
  return <View style={[{ flexDirection: 'row', alignItems: 'center' }, style]}>{children}</View>;
}

export function Section({ title }: { title: string }) {
  return (
    <T semi size={13} sub style={{ marginTop: 10, marginBottom: 6 }}>
      {title}
    </T>
  );
}

export function ListRow({
  title,
  subtitle,
  right,
  onPress,
}: {
  title: string;
  subtitle?: string;
  right?: React.ReactNode;
  onPress?: () => void;
}) {
  const { c } = useTheme();
  return (
    <Pressable
      onPress={onPress}
      disabled={!onPress}
      style={({ pressed }) => ({
        paddingVertical: 12,
        paddingHorizontal: 12,
        backgroundColor: pressed ? c.chip : c.card,
        borderBottomWidth: 1,
        borderBottomColor: c.border,
        flexDirection: 'row',
        alignItems: 'center',
      })}>
      <View style={{ flex: 1 }}>
        <T semi>{title}</T>
        {subtitle ? <T sub size={13}>{subtitle}</T> : null}
      </View>
      {right}
    </Pressable>
  );
}

export function Banner({ text, onPress }: { text: string; onPress?: () => void }) {
  const { c } = useTheme();
  return (
    <Pressable
      onPress={onPress}
      style={({ pressed }) => ({ opacity: pressed && onPress ? 0.6 : 1, backgroundColor: c.warnBg, padding: 12, borderRadius: 4, marginBottom: 10 })}>
      <Text style={{ color: c.warnText, fontFamily: Fonts.semi }}>{text}</Text>
    </Pressable>
  );
}

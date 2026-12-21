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

import { useTheme } from '../lib/theme';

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
        { backgroundColor: c.card, borderRadius: 10, padding: 12, marginBottom: 10, borderWidth: 1, borderColor: c.border },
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
  sub,
  color,
  style,
  numberOfLines,
}: {
  children: React.ReactNode;
  size?: number;
  bold?: boolean;
  sub?: boolean;
  color?: string;
  style?: StyleProp<TextStyle>;
  numberOfLines?: number;
}) {
  const { c } = useTheme();
  return (
    <Text
      numberOfLines={numberOfLines}
      style={[{ fontSize: size, color: color ?? (sub ? c.sub : c.text), fontWeight: bold ? '700' : '400' }, style]}>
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
          borderRadius: 8,
          alignItems: 'center',
          justifyContent: 'center',
        },
        style,
      ]}>
      <Text style={{ color: fg, fontWeight: '700', fontSize: small ? 14 : 16 }}>{title}</Text>
    </Pressable>
  );
}

export function Chip({ label, selected, onPress }: { label: string; selected?: boolean; onPress: () => void }) {
  const { c } = useTheme();
  return (
    <Pressable
      onPress={onPress}
      style={{
        backgroundColor: selected ? c.accent : c.chip,
        paddingVertical: 7,
        paddingHorizontal: 12,
        borderRadius: 16,
        marginRight: 6,
        marginBottom: 6,
      }}>
      <Text style={{ color: selected ? c.onAccent : c.text, fontSize: 14 }}>{label}</Text>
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
            borderRadius: 8,
            paddingHorizontal: 10,
            paddingVertical: 8,
            fontSize: 15,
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
    <T bold size={13} sub style={{ marginTop: 10, marginBottom: 6, textTransform: 'uppercase', letterSpacing: 0.5 }}>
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
        <T>{title}</T>
        {subtitle ? <T sub size={13}>{subtitle}</T> : null}
      </View>
      {right}
    </Pressable>
  );
}

export function Banner({ text, onPress }: { text: string; onPress?: () => void }) {
  const { c } = useTheme();
  return (
    <Pressable onPress={onPress} style={{ backgroundColor: c.warnBg, padding: 12, borderRadius: 8, marginBottom: 10 }}>
      <Text style={{ color: c.warnText, fontWeight: '600' }}>{text}</Text>
    </Pressable>
  );
}

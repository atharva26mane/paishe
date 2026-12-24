import React, { createContext, useCallback, useContext, useEffect, useState } from 'react';
import { useColorScheme } from 'react-native';

import { getSetting, setSetting } from './db';

export type ThemeMode = 'system' | 'dark' | 'light';

export type Colors = {
  bg: string;
  card: string;
  text: string;
  sub: string;
  border: string;
  accent: string;
  onAccent: string;
  chip: string;
  debit: string;
  credit: string;
  refund: string;
  danger: string;
  warnBg: string;
  warnText: string;
  field: string;
};

// "Passbook" (design A): cool paper, ink blue, ruled lines. The popup uses the same values (Widgets.kt).
const LIGHT: Colors = {
  bg: '#EEF1F6',
  card: '#FBFCFE',
  text: '#14213D',
  sub: '#4F5C75',
  border: '#C9D2E3',
  accent: '#1D3FA8',
  onAccent: '#FFFFFF',
  chip: '#E3E8F2',
  debit: '#B3261E',
  credit: '#1E6B45',
  refund: '#1D3FA8',
  danger: '#B3261E',
  warnBg: '#FFF1C2',
  warnText: '#5C4400',
  field: '#FBFCFE',
};

const DARK: Colors = {
  bg: '#101624',
  card: '#171F31',
  text: '#E8ECF6',
  sub: '#9FAAC4',
  border: '#2E3A55',
  accent: '#8FA8FF',
  onAccent: '#0B1020',
  chip: '#222C44',
  debit: '#FF9A90',
  credit: '#7FD8A4',
  refund: '#8FA8FF',
  danger: '#FF9A90',
  warnBg: '#3D3210',
  warnText: '#FFDD85',
  field: '#171F31',
};

/**
 * Font files live in the native module's assets/fonts so the screens and the popup share them.
 * Pick the weight by family name; never add fontWeight next to these (Android would drop to the system font).
 */
export const Fonts = {
  regular: 'PlexSans-Regular',
  semi: 'PlexSans-SemiBold',
  bold: 'PlexSans-Bold',
  mono: 'PlexMono-Regular',
  monoSemi: 'PlexMono-SemiBold',
};

type Ctx = { c: Colors; mode: ThemeMode; dark: boolean; setMode: (m: ThemeMode) => void };

const ThemeCtx = createContext<Ctx>({ c: LIGHT, mode: 'system', dark: false, setMode: () => {} });

export function ThemeProvider({ children }: { children: React.ReactNode }) {
  const system = useColorScheme();
  const [mode, setModeState] = useState<ThemeMode>('system');

  useEffect(() => {
    getSetting('theme')
      .then((v) => {
        if (v === 'dark' || v === 'light' || v === 'system') setModeState(v);
      })
      .catch(() => {});
  }, []);

  const setMode = useCallback((m: ThemeMode) => {
    setModeState(m);
    setSetting('theme', m).catch(() => {});
  }, []);

  const dark = mode === 'dark' || (mode === 'system' && system === 'dark');
  return <ThemeCtx.Provider value={{ c: dark ? DARK : LIGHT, mode, dark, setMode }}>{children}</ThemeCtx.Provider>;
}

export function useTheme() {
  return useContext(ThemeCtx);
}

export function typeColor(c: Colors, type: string) {
  return type === 'DEBIT' ? c.debit : type === 'CREDIT' ? c.credit : c.refund;
}

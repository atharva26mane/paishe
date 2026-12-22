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

const LIGHT: Colors = {
  bg: '#F4F4F4',
  card: '#FFFFFF',
  text: '#111111',
  sub: '#555555',
  border: '#D0D0D0',
  accent: '#1565C0',
  onAccent: '#FFFFFF',
  chip: '#E6E6E6',
  debit: '#C62828',
  credit: '#2E7D32',
  refund: '#1565C0',
  danger: '#C62828',
  warnBg: '#FFF3CD',
  warnText: '#5C4400',
  field: '#FFFFFF',
};

const DARK: Colors = {
  bg: '#121212',
  card: '#1E1E1E',
  text: '#EEEEEE',
  sub: '#AAAAAA',
  border: '#3A3A3A',
  accent: '#64B5F6',
  onAccent: '#000000',
  chip: '#333333',
  debit: '#EF9A9A',
  credit: '#A5D6A7',
  refund: '#90CAF9',
  danger: '#EF9A9A',
  warnBg: '#4A3B00',
  warnText: '#FFE08A',
  field: '#2A2A2A',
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

import { router } from 'expo-router';
import React from 'react';
import { Pressable } from 'react-native';

import { formatMoney } from '../lib/money';
import { useTheme } from '../lib/theme';
import type { Totals } from '../lib/totals';
import { T } from './ui';

/** "₹X under review", shown beside every total that leaves something out until he decides. */
export function UnderReview({ totals, onPress }: { totals: Pick<Totals, 'review' | 'reviewCount'> | undefined; onPress?: () => void }) {
  const { c } = useTheme();
  if (!totals?.reviewCount) return null;
  return (
    <Pressable
      accessibilityRole="button"
      onPress={onPress ?? (() => router.push('/review'))}
      style={({ pressed }) => ({ opacity: pressed ? 0.6 : 1, minHeight: 40, justifyContent: 'center' })}>
      <T size={13} semi color={c.warnText} style={{ backgroundColor: c.warnBg, paddingHorizontal: 8, paddingVertical: 4, borderRadius: 4, alignSelf: 'flex-start' }}>
        {formatMoney(totals.review)} under review, not counted yet ›
      </T>
    </Pressable>
  );
}

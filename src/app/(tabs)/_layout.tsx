import { Tabs } from 'expo-router';
import React from 'react';
import { Text, View } from 'react-native';

import { Fonts, useTheme } from '../../lib/theme';

/** Text-only tabs with a small underline under the open one. */
function label(title: string) {
  return function TabLabel({ focused, color }: { focused: boolean; color: unknown }) {
    const { c } = useTheme();
    return (
      <View style={{ borderBottomWidth: 2, borderBottomColor: focused ? c.accent : 'transparent', paddingBottom: 3 }}>
        <Text numberOfLines={1} style={{ color: color as string, fontSize: 11.5, fontFamily: focused ? Fonts.bold : Fonts.regular }}>
          {title}
        </Text>
      </View>
    );
  };
}

export default function TabsLayout() {
  const { c } = useTheme();
  return (
    <Tabs
      screenOptions={{
        headerStyle: { backgroundColor: c.card },
        headerTintColor: c.text,
        headerTitleStyle: { fontFamily: Fonts.bold, fontWeight: '400' },
        tabBarStyle: { backgroundColor: c.card, borderTopColor: c.border },
        tabBarActiveTintColor: c.accent,
        tabBarInactiveTintColor: c.sub,
        tabBarIconStyle: { display: 'none' },
        tabBarHideOnKeyboard: true,
        tabBarItemStyle: { justifyContent: 'center', paddingHorizontal: 0 },
      }}>
      <Tabs.Screen name="index" options={{ title: 'Home', headerShown: false, tabBarLabel: label('Home') }} />
      <Tabs.Screen name="transactions" options={{ title: 'Transactions', headerShown: false, tabBarLabel: label('Transactions') }} />
      <Tabs.Screen name="reports" options={{ title: 'AI Reports', tabBarLabel: label('AI Reports') }} />
      <Tabs.Screen name="settings" options={{ title: 'Settings', tabBarLabel: label('Settings') }} />
    </Tabs>
  );
}

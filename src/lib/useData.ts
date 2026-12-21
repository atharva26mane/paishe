import { useFocusEffect } from 'expo-router';
import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { AppState } from 'react-native';

import PaisheNative from './native';

/** Loads data, and reloads on screen focus, app resume and whenever native code saves something. */
export function useData<T>(loader: () => Promise<T>, deps: unknown[] = []) {
  const [data, setData] = useState<T | undefined>(undefined);
  const [error, setError] = useState<string | null>(null);
  const loaderRef = useRef(loader);
  useLayoutEffect(() => {
    loaderRef.current = loader;
  });

  const reload = useCallback(async () => {
    try {
      const d = await loaderRef.current();
      setData(d);
      setError(null);
    } catch (e) {
      setError(String(e));
    }
  }, []);

  const depKey = JSON.stringify(deps);
  useEffect(() => {
    reload();
  }, [reload, depKey]);

  useFocusEffect(
    useCallback(() => {
      reload();
    }, [reload]),
  );

  useEffect(() => {
    const sub = PaisheNative.addListener('onDataChanged', () => {
      reload();
    });
    const app = AppState.addEventListener('change', (s) => {
      if (s === 'active') reload();
    });
    return () => {
      sub.remove();
      app.remove();
    };
  }, [reload]);

  return { data, error, reload };
}

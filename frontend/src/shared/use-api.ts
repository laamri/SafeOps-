import { useCallback, useEffect, useRef, useState } from 'react';
import { api } from '../api';

export type Loaded<T> = { data: T | undefined; error: unknown; loading: boolean; reload: () => void };

/**
 * Loads data from the api layer and loads it again whenever the data changes (an action on
 * another screen, the scenario panel, another browser tab). Only the latest answer is kept.
 */
export function useApi<T>(load: () => Promise<T>, deps: unknown[]): Loaded<T> {
  const [state, setState] = useState<{ data: T | undefined; error: unknown; loading: boolean }>({ data: undefined, error: null, loading: true });
  const loader = useRef(load);
  loader.current = load;
  const sequence = useRef(0);

  const reload = useCallback(() => {
    const mine = ++sequence.current;
    loader.current().then(
      data => { if (mine === sequence.current) setState({ data, error: null, loading: false }); },
      error => { if (mine === sequence.current) setState({ data: undefined, error, loading: false }); },
    );
  }, []);

  useEffect(() => {
    setState(s => ({ ...s, loading: true }));
    reload();
    return api.subscribe(reload);
  }, deps); // eslint-disable-line react-hooks/exhaustive-deps

  return { ...state, reload };
}

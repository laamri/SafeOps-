import { useEffect, useRef } from 'react';
import { accessToken } from '../auth';

const base = import.meta.env.VITE_API_BASE_URL ?? '';

/** SSE invalidates snapshots. REST remains the authority and also covers dropped streams. */
export function useLiveUpdates(path: string | null, reload: () => void, authenticated = false) {
  const latest = useRef(reload);
  latest.current = reload;

  useEffect(() => {
    if (!path) return;
    const controller = new AbortController();
    let cursor = '';
    let connected = false;
    let retry: number | undefined;
    let invalidate: number | undefined;
    const refresh = () => {
      if (invalidate !== undefined) return;
      invalidate = window.setTimeout(() => { invalidate = undefined; latest.current(); }, 100);
    };
    const poll = window.setInterval(() => {
      if (!connected && document.visibilityState === 'visible') refresh();
    }, 5000);
    const visible = () => { if (document.visibilityState === 'visible') refresh(); };
    document.addEventListener('visibilitychange', visible);

    async function connect() {
      try {
        const headers = new Headers({ Accept: 'text/event-stream' });
        if (cursor) headers.set('Last-Event-ID', cursor);
        if (authenticated) {
          const token = await accessToken();
          if (!token) return;
          headers.set('Authorization', 'Bearer ' + token);
          const organization = sessionStorage.getItem('tiko.staff-tenant');
          if (organization) headers.set('X-Tiko-Organization', organization);
        }
        const response = await fetch(base + path, { headers, signal: controller.signal, cache: 'no-store' });
        if (!response.ok || !response.body || !response.headers.get('Content-Type')?.includes('text/event-stream')) return;
        connected = true;
        refresh();
        const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
        let buffer = '';
        for (;;) {
          const { value, done } = await reader.read();
          if (done) break;
          buffer += value;
          const frames = buffer.split(/\r?\n\r?\n/);
          buffer = frames.pop() ?? '';
          for (const frame of frames) {
            const id = /^id:\s*(.+)$/m.exec(frame)?.[1]?.trim();
            const event = /^event:\s*(.+)$/m.exec(frame)?.[1]?.trim();
            if (id) cursor = id;
            if (event === 'change' || event === 'reset') refresh();
          }
        }
      } catch {
        // Abort and network loss both leave REST reconciliation available.
      } finally {
        connected = false;
        if (!controller.signal.aborted) retry = window.setTimeout(() => void connect(), 1500);
      }
    }

    void connect();
    return () => {
      controller.abort();
      window.clearTimeout(retry);
      window.clearTimeout(invalidate);
      window.clearInterval(poll);
      document.removeEventListener('visibilitychange', visible);
    };
  }, [path, authenticated]);
}

/** Helpers for tests that drive the api layer with fake timers (each call waits 120 ms). */
import { vi } from 'vitest';
import { ApiError } from './api';

async function settle<T>(promise: Promise<T>) {
  const outcome = promise.then(value => ({ ok: true as const, value }), error => ({ ok: false as const, error }));
  await vi.advanceTimersByTimeAsync(200);
  return outcome;
}

/** The call must succeed; returns its answer. */
export async function ok<T>(promise: Promise<T>): Promise<T> {
  const r = await settle(promise);
  if (!r.ok) throw r.error;
  return r.value;
}

/** The call must be refused; returns the error code the server sent. */
export async function refused(promise: Promise<unknown>): Promise<string> {
  const r = await settle(promise);
  if (r.ok) throw new Error('expected a refusal, got a success');
  if (!(r.error instanceof ApiError)) throw r.error;
  return r.error.code;
}

/** Freezes "now" at an instant (ISO, UTC). */
export function at(iso: string) {
  vi.setSystemTime(new Date(iso));
}

/**
 * Fix 2: one single "today", the Africa/Casablanca date, from src/clock.ts.
 * Tests run with the machine in America/Los_Angeles (vitest.config.ts). At 2026-12-01 03:00 UTC it
 * is still Nov 30 there, but already Dec 1 in Casablanca, whether Casablanca is UTC+1 or UTC+0.
 * (tzdata 2026e moves Morocco back to UTC+0 in late 2026, so no test may assume a fixed offset.)
 */
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { TIME_ZONE, addDays, casablancaTime, dayOf, daysInMonth, firstOfNextMonth, today } from './clock';

const CROSSING = '2026-12-01T03:00:00Z'; // Nov 30 in Los Angeles, Dec 1 in Casablanca
const at = (iso: string) => vi.setSystemTime(new Date(iso));

describe('clock', () => {
  beforeEach(() => { vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });

  it('gives the Casablanca date, not the machine date', () => {
    at(CROSSING);
    expect(new Date().getDate()).toBe(30); // the machine (Los Angeles) is still on Nov 30
    expect(today()).toBe('2026-12-01');
  });

  it('turns a Casablanca wall-clock time into the instant that reads that time in Casablanca', () => {
    for (const [day, time] of [['2026-01-15', '09:30'], ['2026-06-15', '14:00'], ['2026-12-01', '09:30']]) {
      const instant = casablancaTime(day, time);
      expect(dayOf(instant)).toBe(day);
      expect(new Date(instant).toLocaleTimeString('en-GB', { timeZone: TIME_ZONE, hour: '2-digit', minute: '2-digit' })).toBe(time);
    }
  });

  it('does day arithmetic on plain days', () => {
    expect(addDays('2026-12-30', 3)).toBe('2027-01-02');
    expect(firstOfNextMonth('2026-12-15')).toBe('2027-01-01');
    expect(daysInMonth('2027-02-10')).toBe(28);
  });
});

// Due dates, the daily job and the first-month prorata are computed by the server on its own
// Africa/Casablanca clock (platform-service: BillingLifecycleTest, StatusMachineTest, SignupTest).

describe('no other source of dates', () => {
  const root = fileURLToPath(new URL('.', import.meta.url));
  const files = (readdirSync(root, { recursive: true }) as string[])
    .filter(f => /\.(ts|tsx)$/.test(f) && !f.endsWith('.test.ts') && !f.endsWith('clock.ts'));
  const read = (f: string) => readFileSync(join(root, f), 'utf8');

  it('no file reads the calendar from the browser clock', { timeout: 30000 }, () => {
    const offenders = files.filter(f => /\.(getFullYear|getMonth|getDate|getDay|setDate|setHours|setMonth)\(/.test(read(f)));
    expect(offenders).toEqual([]);
  });

  it('every date or time shown is formatted in a fixed time zone', { timeout: 30000 }, () => {
    // each toLocale*String( call must name a timeZone in its arguments (looked for in the next 250 characters)
    const offenders = files.flatMap(f => {
      const text = read(f);
      return [...text.matchAll(/toLocale(Date|Time)?String\(/g)]
        .filter(m => !/timeZone/.test(text.slice(m.index, m.index + 250)))
        .map(m => `${f}: ${text.slice(m.index, m.index + 80)}`);
    });
    expect(offenders).toEqual([]);
  });
});

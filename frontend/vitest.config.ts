import { defineConfig } from 'vitest/config';

// Unit tests of the rules (src/**/*.test.ts). The phone layout check is a Playwright test in tests/.
export default defineConfig({
  test: {
    include: ['src/**/*.test.ts'],
    environment: 'node',
    // A machine far from Casablanca: when it is still Nov 30 here, it is already Dec 1 there.
    // Any date taken from the machine's calendar instead of src/clock.ts makes a test fail.
    env: { TZ: 'America/Los_Angeles' },
  },
});

import { defineConfig, devices } from '@playwright/test';

/**
 * Phone layout check of the public pages (npm run test:mobile).
 * By default it starts the Vite dev server itself; set BASE_URL to test a server already running.
 */
const baseURL = process.env.BASE_URL ?? 'http://127.0.0.1:4173';

export default defineConfig({
  testDir: 'tests',
  reporter: 'list',
  use: { ...devices['Desktop Chrome'], baseURL },
  webServer: process.env.BASE_URL ? undefined : {
    command: 'npx vite --host 127.0.0.1 --port 4173 --strictPort',
    url: baseURL,
    reuseExistingServer: false,
    timeout: 120_000,
  },
});

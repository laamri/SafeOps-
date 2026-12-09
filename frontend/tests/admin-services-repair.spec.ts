/**
 * Browser test, regression: a service saved while the organization had no site stayed without a
 * queue (closed, unseen by citizens). The administrator's visit to Prestations opens the missing
 * queue (and the organization's first site), without any extra click.
 *
 * Runs against the running stack, with the accounts written by `python scripts/e2e/scenario.py`,
 * which leaves organization B (no setup wizard) a service without a queue ("unlinkedServiceB").
 *   BASE_URL=http://localhost:3000 npx playwright test tests/admin-services-repair.spec.ts
 * In a container, PW_HOST_RULES maps localhost to the host (see citizen-booking.spec.ts).
 */
import { readFileSync, existsSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { expect, test } from '@playwright/test';

const accountsFile = resolve(fileURLToPath(new URL('.', import.meta.url)), '../../.env.e2e-accounts.json');
const accounts = existsSync(accountsFile) ? JSON.parse(readFileSync(accountsFile, 'utf-8')) as Record<string, string> : {};
const rules = process.env.PW_HOST_RULES;

test.use({ launchOptions: rules ? { args: ['--host-resolver-rules=' + rules] } : {} });
test.skip(!accounts.adminB || !accounts.unlinkedServiceB || !process.env.BASE_URL,
  'run scripts/e2e/scenario.py first and set BASE_URL to the portal');

test('the administrator opening Prestations opens the queue a service was missing', async ({ page }) => {
  const publicQueues = () => page.evaluate(async organization =>
    (await (await fetch(`/api/public/organizations/org-${organization}/queues`)).json()) as { name: string; open: boolean }[],
  accounts.organizationB);

  await page.goto('/access');
  await page.getByRole('button', { name: 'Se connecter' }).click();
  await page.locator('#username').fill(accounts.adminB);
  await page.locator('#password').fill(accounts.password);
  await page.locator('#kc-login').click();
  await expect(page).toHaveURL(/\/app\//, { timeout: 15_000 });
  expect((await publicQueues()).map(q => q.name)).not.toContain(accounts.unlinkedServiceB);

  await page.goto('/app/operations/services');
  const row = page.locator('article', { hasText: accounts.unlinkedServiceB });
  await expect(row).toBeVisible({ timeout: 15_000 });
  // repaired by the visit: no "Créer une file" left on the row, and citizens see it, open
  await expect(row.getByRole('button', { name: 'Créer une file' })).toHaveCount(0, { timeout: 15_000 });
  await expect.poll(async () => (await publicQueues()).find(q => q.name === accounts.unlinkedServiceB)?.open,
    { timeout: 15_000 }).toBe(true);
});

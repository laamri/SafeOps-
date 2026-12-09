/**
 * Browser test, regression: an address that serves no organization (unknown, or the organization is
 * suspended) said nothing and showed the Tiko home page. It now says the space is unavailable; the
 * portal keeps the home page.
 *   BASE_URL=http://localhost:3000 npx playwright test tests/organization-address.spec.ts
 * In a container, PW_HOST_RULES maps *.localhost to the host (see citizen-booking.spec.ts).
 */
import { expect, test } from '@playwright/test';

const rules = process.env.PW_HOST_RULES;
test.use({ launchOptions: rules ? { args: ['--host-resolver-rules=' + rules] } : {} });
test.skip(!process.env.BASE_URL, 'set BASE_URL to the portal');

test('an address that serves no organization says so, instead of the Tiko home page', async ({ page }) => {
  const portal = new URL(process.env.BASE_URL!);
  await page.goto(`${portal.protocol}//nobody-${Date.now()}.localhost:${portal.port}/`);
  await expect(page.getByTestId('organization-unavailable')).toContainText('Espace indisponible', { timeout: 15_000 });
  await expect(page.getByRole('link', { name: 'Créer votre espace' })).toHaveCount(0);

  await page.goto('/');
  await expect(page.getByRole('link', { name: 'Créer votre espace' }).first()).toBeVisible();
});

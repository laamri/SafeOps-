/**
 * Browser test, regression: an invitation opened while signed in with another account (here the
 * organization's administrator) was refused with a bare "Action impossible". The page now says why
 * and "Changer de compte" signs in with the invited address, back on the invitation, which is accepted.
 *
 * Needs the accounts written by `python scripts/e2e/scenario.py` (adminA, invited, pendingInvite).
 *   BASE_URL=http://localhost:3000 npx playwright test tests/invitation-switch-account.spec.ts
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
test.skip(!accounts.adminA || !accounts.invited || !accounts.pendingInvite || !process.env.BASE_URL,
  'run scripts/e2e/scenario.py first and set BASE_URL to the portal');

test('an invitation opened with the wrong account can be accepted after switching accounts', async ({ page }) => {
  await page.goto('/access');
  await page.getByRole('button', { name: 'Se connecter' }).click();
  await page.locator('#username').fill(accounts.adminA);
  await page.locator('#password').fill(accounts.password);
  await page.locator('#kc-login').click();
  await expect(page).toHaveURL(/\/app\//, { timeout: 15_000 });

  await page.goto('/join?token=' + encodeURIComponent(accounts.pendingInvite));
  await page.getByRole('button', { name: 'Accepter et ouvrir mon espace' }).click();
  const notice = page.getByTestId('invitation-other-account');
  await expect(notice).toContainText('destinée à une autre adresse');

  await notice.getByRole('button', { name: 'Changer de compte' }).click();
  await page.locator('#username').fill(accounts.invited);
  await page.locator('#password').fill(accounts.password);
  await page.locator('#kc-login').click();

  await expect(page).toHaveURL(/\/join\?token=/, { timeout: 15_000 });
  await page.getByRole('button', { name: 'Accepter et ouvrir mon espace' }).click();
  await expect(page).toHaveURL(/\/app\//, { timeout: 15_000 });
});

/** The latest e-mail Mailpit received for `to` (MAILPIT_URL: its API, http://localhost:8025 on the host). */
async function lastMailText(to: string) {
  const mailpit = process.env.MAILPIT_URL ?? 'http://localhost:8025';
  for (let attempt = 0; attempt < 30; attempt++) {
    const found = await (await fetch(`${mailpit}/api/v1/search?query=${encodeURIComponent(`to:"${to}"`)}`)).json() as { messages: { ID: string }[] };
    if (found.messages?.length) return (await (await fetch(`${mailpit}/api/v1/message/${found.messages[0].ID}`)).json() as { Text: string }).Text;
    await new Promise(done => setTimeout(done, 1000));
  }
  throw new Error('no e-mail for ' + to);
}

test('an invited address without account creates it from the invitation, then accepts it', async ({ page }) => {
  test.skip(!accounts.unregistered || !accounts.unregisteredInvite, 'run scripts/e2e/scenario.py first');
  await page.goto('/access');
  await page.getByRole('button', { name: 'Se connecter' }).click();
  await page.locator('#username').fill(accounts.adminA);
  await page.locator('#password').fill(accounts.password);
  await page.locator('#kc-login').click();
  await expect(page).toHaveURL(/\/app\//, { timeout: 15_000 });

  await page.goto('/join?token=' + encodeURIComponent(accounts.unregisteredInvite));
  await page.getByRole('button', { name: 'Accepter et ouvrir mon espace' }).click();
  await page.getByTestId('invitation-other-account').getByRole('button', { name: 'Créer le compte de l’adresse invitée' }).click();

  // Keycloak's registration form (the fields the realm asks for)
  await expect(page.locator('#kc-register-form')).toBeVisible({ timeout: 15_000 });
  for (const [field, value] of [['#firstName', 'Nouvel'], ['#lastName', 'Agent'], ['#email', accounts.unregistered],
    ['#username', accounts.unregistered], ['#password', accounts.password], ['#password-confirm', accounts.password]]) {
    if (await page.locator(field).count()) await page.locator(field).fill(value);
  }
  await page.locator('#kc-register-form [type="submit"]').click();

  // the verification link of the e-mail, then a password if the realm asks for it after
  const link = /(https?:\/\/\S+login-actions\/action-token\?\S+)/.exec(await lastMailText(accounts.unregistered))?.[1];
  expect(link).toBeTruthy();
  await page.goto(link!);
  if (await page.locator('#password-new').count()) {
    await page.locator('#password-new').fill(accounts.password);
    await page.locator('#password-confirm').fill(accounts.password);
    await page.locator('[type="submit"]').first().click();
  }
  const back = page.getByRole('link', { name: /back to application|retour/i });
  if (await back.count()) await back.click();

  await expect(page).toHaveURL(/\/join\?token=/, { timeout: 15_000 });
  await page.getByRole('button', { name: 'Accepter et ouvrir mon espace' }).click();
  await expect(page).toHaveURL(/\/app\//, { timeout: 15_000 });
});

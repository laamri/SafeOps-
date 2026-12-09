/**
 * Browser test of the citizen journey against the RUNNING Docker Compose stack, at an organization's
 * own address: sign in, find how to book from "Mes rendez-vous", book the first free slot (the form
 * opens on the first day that has one), see the appointment in "Mes rendez-vous".
 *
 * Needs the accounts written by `python scripts/e2e/scenario.py` (.env.e2e-accounts.json, gitignored):
 * the "resident" citizen, enrolled at the organization whose address is "residentAddress".
 *   BASE_URL=<residentAddress> npx playwright test tests/citizen-booking.spec.ts
 * In a container, PW_HOST_RULES maps *.localhost to the host, for example
 *   PW_HOST_RULES="MAP *.localhost host.docker.internal, MAP localhost host.docker.internal"
 */
import { readFileSync, existsSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { expect, test } from '@playwright/test';

const accountsFile = resolve(fileURLToPath(new URL('.', import.meta.url)), '../../.env.e2e-accounts.json');
const accounts = existsSync(accountsFile) ? JSON.parse(readFileSync(accountsFile, 'utf-8')) as Record<string, string> : {};
const rules = process.env.PW_HOST_RULES;

test.use({ launchOptions: rules ? { args: ['--host-resolver-rules=' + rules] } : {} });
test.skip(!accounts.resident || !accounts.residentAddress || !process.env.BASE_URL,
  'run scripts/e2e/scenario.py first and set BASE_URL to the residentAddress it wrote');

test('a citizen books from the organization address', async ({ page }) => {
  await page.goto(accounts.residentAddress + '/citizen');
  await page.getByRole('button', { name: 'Se connecter' }).click();
  await page.locator('#username').fill(accounts.resident);
  await page.locator('#password').fill(accounts.password);
  await page.locator('#kc-login').click();

  // "Mes rendez-vous" leads to booking
  const book = page.getByTestId('book-appointment');
  await expect(book).toBeVisible({ timeout: 15_000 });
  const before = await page.locator('main').innerText();
  await book.click();
  await expect(page).toHaveURL(/\/citizen\/services$/);
  await expect(page.getByRole('navigation', { name: 'Espace citoyen' }).locator('[aria-current="page"]')).toHaveText('Prestations');
  // signed in: not invited to sign in again
  await expect(page.getByTestId('my-space')).toHaveText('Mon espace', { timeout: 15_000 });

  await page.getByRole('link', { name: 'Prendre rendez-vous' }).first().click();
  // the form looks for the first day with a free slot by itself
  const slot = page.locator('button.slot').first();
  await expect(slot).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('Aucun créneau disponible ce jour.')).toHaveCount(0);
  const day = await page.locator('input[type="date"]').inputValue();
  const time = (await slot.innerText()).trim();
  await slot.click();
  await page.locator('input[name="name"]').fill('Usager Navigateur');
  await page.getByRole('button', { name: 'Confirmer le rendez-vous' }).click();

  await expect(page).toHaveURL(/\/citizen$/);
  const [year, month, date] = day.split('-').map(Number);
  const label = new Date(year, month - 1, date).toLocaleDateString('fr-FR', { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' });
  // one more appointment at that time (a slot can hold several, one per counter)
  const at = `${label} ${time}`;
  const already = before.split(at).length - 1;
  await expect(page.getByText(at)).toHaveCount(already + 1);
});

test('after the entrance QR code, an appointment that is not due yet says when arrival opens', async ({ page }) => {
  await page.goto(accounts.residentAddress + '/citizen');
  await page.getByRole('button', { name: 'Se connecter' }).click();
  await page.locator('#username').fill(accounts.resident);
  await page.locator('#password').fill(accounts.password);
  await page.locator('#kc-login').click();
  await expect(page.getByTestId('book-appointment')).toBeVisible({ timeout: 15_000 });
  // (the proof is only checked when the arrival is confirmed)
  await page.goto(accounts.residentAddress + '/citizen?proof=ScanTestProof_0123456789');
  // each booked appointment either offers the confirmation (due now) or says when it opens: never nothing
  await expect(page.getByTestId('arrival-window').or(page.getByRole('button', { name: 'Valider mon arrivée' })).first())
    .toBeVisible({ timeout: 15_000 });
});

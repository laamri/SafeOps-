/**
 * Fix 6: the public customer pages at phone width (375 px).
 * Checked on each page: no sideways scrolling, nothing sticking out of the screen, a side gutter,
 * every tap target at least 44 px high, no text under 12 px, no cut text.
 * The floating PROTOTYPE panel is left out: it goes away with the real backend.
 */
import { expect, test, type Page } from '@playwright/test';

test.use({ viewport: { width: 375, height: 812 }, isMobile: true, hasTouch: true });

type Report = { scrollWidth: number; width: number; outside: string[]; smallTargets: string[]; tinyText: string[]; clipped: string[]; gutters: number[] };

async function audit(page: Page): Promise<Report> {
  return page.evaluate(() => {
    const W = window.innerWidth;
    const visible = (el: Element) => { const r = el.getBoundingClientRect(); const s = getComputedStyle(el); return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none'; };
    const notProto = (el: Element) => !el.closest('.proto-switcher, .proto-switcher-button');
    const name = (el: Element) => `${el.tagName.toLowerCase()}.${[...el.classList].join('.')} "${((el as HTMLElement).innerText || (el as HTMLInputElement).placeholder || '').trim().slice(0, 30)}"`;
    const content = [...document.querySelectorAll('.client-app *')].filter(el => visible(el) && notProto(el));
    return {
      scrollWidth: document.documentElement.scrollWidth,
      width: W,
      outside: content.filter(el => { const r = el.getBoundingClientRect(); return r.right > W + 0.5 || r.left < -0.5; }).map(name),
      smallTargets: content.filter(el => el.matches('a, button, input, select, textarea') && !el.matches('[type=checkbox], [type=radio]'))
        .filter(el => el.getBoundingClientRect().height < 44).map(el => `${name(el)} h=${Math.round(el.getBoundingClientRect().height)}`),
      tinyText: content.filter(el => [...el.childNodes].some(n => n.nodeType === 3 && n.textContent!.trim()))
        .filter(el => parseFloat(getComputedStyle(el).fontSize) < 12).map(el => `${name(el)} ${getComputedStyle(el).fontSize}`),
      clipped: content.filter(el => el.children.length === 0 && (el as HTMLElement).innerText && el.scrollWidth > el.clientWidth + 1 && getComputedStyle(el).overflow !== 'visible').map(name),
      gutters: [...document.querySelectorAll('.client-app main .soft-card')].filter(visible).flatMap(el => { const r = el.getBoundingClientRect(); return [Math.round(r.left), Math.round(W - r.right)]; }),
    };
  });
}

function expectPhoneFriendly(report: Report) {
  expect(report.scrollWidth, 'sideways scrolling').toBeLessThanOrEqual(report.width);
  expect(report.outside, 'elements outside the screen').toEqual([]);
  expect(report.smallTargets, 'tap targets under 44px').toEqual([]);
  expect(report.tinyText, 'text under 12px').toEqual([]);
  expect(report.clipped, 'cut text').toEqual([]);
  for (const gutter of report.gutters) expect(gutter, 'side gutter').toBeGreaterThanOrEqual(12);
}

test.beforeEach(async ({ page }) => {
  // fresh example data for each page
  await page.goto('/');
  await page.evaluate(() => localStorage.clear());
});

test('queue page from the QR code', async ({ page }) => {
  await page.goto('/q/k7p2xq');
  await expect(page.getByTestId('take-ticket')).toBeVisible();
  expectPhoneFriendly(await audit(page));
});

test('ticket tracking page', async ({ page }) => {
  await page.goto('/q/k7p2xq');
  await page.getByTestId('take-ticket').click();
  await expect(page.getByTestId('ticket-code')).toBeVisible();
  expectPhoneFriendly(await audit(page));
});

test('appointment booking by e-mail', async ({ page }) => {
  await page.goto('/q/k7p2xq/rdv');
  await expect(page.getByRole('button', { name: /Confirmer le rendez-vous/ })).toBeVisible();
  expectPhoneFriendly(await audit(page));
});

test('appointment management link, and the confirmation after booking', async ({ page }) => {
  await page.goto('/rdv/exemple-lien-2');
  await expect(page.locator('.manage-card')).toBeVisible();
  expectPhoneFriendly(await audit(page));

  await page.goto('/q/k7p2xq/rdv');
  await page.getByRole('button', { name: '10:00', exact: true }).click(); // 09:30 tomorrow is already booked in the examples
  await page.locator('input[name=name]').fill('Test');
  await page.locator('input[name=email]').fill('phone-test@example.com');
  await page.getByRole('button', { name: /Confirmer le rendez-vous/ }).click();
  await expect(page.getByTestId('manage-link')).toBeVisible();
  expectPhoneFriendly(await audit(page));
});

test('neutral "service unavailable" page', async ({ page }) => {
  await page.goto('/q/k7p2xq');
  // the platform suspends the organization (here through the PROTOTYPE panel)
  await page.getByTestId('scenario-open').click();
  await page.getByTestId('scenario-status').selectOption('SUSPENDED');
  await page.locator('.proto-switcher .icon-button').click();
  await expect(page.getByTestId('service-unavailable')).toBeVisible();
  expectPhoneFriendly(await audit(page));
});

test('the portal lists no organization: a citizen goes to the address of their own', async ({ page }) => {
  let listed = false;
  await page.route('**/api/public/organizations', route => { listed = true; return route.fulfill({ status: 404 }); });
  await page.goto('/citizen/services');
  await expect(page.getByTestId('no-organization')).toBeVisible();
  await expect(page.getByRole('link', { name: 'Voir les prestations' })).toHaveCount(0);
  expect(listed).toBe(false);
  expectPhoneFriendly(await audit(page));
});

test('citizen arrival rejects a QR link from another origin', async ({ page }) => {
  await page.goto('/citizen/arrival');
  await page.getByRole('textbox', { name: 'Lien du QR code' }).fill('https://example.com/arrival/o.invalid-proof');
  await page.getByRole('button', { name: 'Continuer' }).click();
  await expect(page.getByRole('alert')).toBeVisible();
  await expect(page).toHaveURL(/\/citizen\/arrival$/);
  expectPhoneFriendly(await audit(page));
});

test('the live ticket resumes with its SSE cursor and rereads REST', async ({ page }) => {
  let next = 'WAITING';
  let lastEventId: string | undefined;
  let connections = 0;
  const ticket = 'ef132852-07f9-45be-a355-f2882117b1a3';
  await page.route('**/api/public/tickets/' + ticket, route => route.fulfill({ json: {
    id: ticket, code: 'A-001', status: next, queueName: 'Accueil', counter: 'Guichet 2',
    position: 2, estimatedWaitMinutes: 8, createdAt: new Date().toISOString(), readOnly: false,
  } }));
  await page.route('**/api/public/live/tickets/' + ticket, route => {
    if (++connections > 1) {
      lastEventId = route.request().headers()['last-event-id'];
      next = 'CALLED';
    }
    return route.fulfill({
      contentType: 'text/event-stream',
      body: 'id: test:' + connections + '\nevent: change\ndata: {}\n\n',
    });
  });
  await page.goto('/ticket/' + ticket);
  await expect(page.getByText(/Guichet 2/)).toBeVisible();
  expect(lastEventId).toBe('test:1');
});

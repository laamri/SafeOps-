/**
 * Browser test of the arrival page's camera scanner, against a running frontend (BASE_URL, for
 * example an organization's address). The camera is replaced by a video stream that shows a real
 * entrance QR code, drawn with the same QR library as the staff arrival screen.
 *   BASE_URL=http://<handle>.localhost:3000 npx playwright test tests/arrival-scan.spec.ts
 * In a container, PW_HOST_RULES maps *.localhost to the host (see citizen-booking.spec.ts).
 */
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { QRCodeSVG } from 'qrcode.react';
import { expect, test, type Page } from '@playwright/test';

const rules = process.env.PW_HOST_RULES;
test.use({ launchOptions: rules ? { args: ['--host-resolver-rules=' + rules] } : {} });
test.skip(!process.env.BASE_URL, 'set BASE_URL to a running frontend');

const proof = 'ScanTestProof_0123456789';

/** The camera films this QR code (an SVG drawn on a canvas, streamed like a camera). */
async function cameraShowing(page: Page, text: string) {
  const markup = renderToStaticMarkup(createElement(QRCodeSVG, { value: text, size: 320, marginSize: 4 }));
  // an SVG drawn from a data URL needs its namespace
  const svg = markup.includes('xmlns=') ? markup : markup.replace('<svg', '<svg xmlns="http://www.w3.org/2000/svg"');
  await page.addInitScript((source: string) => {
    navigator.mediaDevices.getUserMedia = async () => {
      const canvas = document.createElement('canvas');
      canvas.width = 480; canvas.height = 480;
      const context = canvas.getContext('2d')!;
      const image = new Image();
      image.src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(source);
      await image.decode();
      const draw = () => {
        context.fillStyle = '#fff';
        context.fillRect(0, 0, 480, 480);
        context.drawImage(image, 80, 80, 320, 320);
        requestAnimationFrame(draw);
      };
      draw();
      return canvas.captureStream(15);
    };
  }, svg);
}

test('the citizen scans the entrance QR code with the camera', async ({ page }) => {
  await cameraShowing(page, `https://another-address.example/arrival/${proof}?organization=org-x`);
  await page.goto('/citizen/arrival');
  await page.getByTestId('start-scan').click();
  // (the scanner may already have read the code and left the page: no check that it is shown)
  // the proof is kept, the page stays on this address
  await expect(page).toHaveURL(new RegExp(`^${process.env.BASE_URL}/arrival/${proof}$`), { timeout: 15_000 });
});

test('a QR code that is not an entrance code is refused and scanning goes on', async ({ page }) => {
  await cameraShowing(page, 'https://example.com/menu');
  await page.goto('/citizen/arrival');
  await page.getByTestId('start-scan').click();
  await expect(page.getByRole('alert')).toHaveText('Ce code ne correspond pas à un QR code d’entrée.', { timeout: 15_000 });
  await expect(page).toHaveURL(/\/citizen\/arrival$/);
  await expect(page.getByTestId('qr-scanner')).toBeVisible();
});

test('without a camera the link can still be pasted', async ({ page }) => {
  await page.addInitScript(() => {
    navigator.mediaDevices.getUserMedia = async () => { throw new DOMException('denied', 'NotAllowedError'); };
  });
  await page.goto('/citizen/arrival');
  await page.getByTestId('start-scan').click();
  await expect(page.getByTestId('scanner-failure')).toContainText('caméra a été refusé');
  await page.getByText('Ou coller le lien du QR code').click();
  await page.getByLabel('Lien du QR code').fill(`/arrival/${proof}`);
  await page.getByRole('button', { name: 'Continuer' }).click();
  await expect(page).toHaveURL(new RegExp(`/arrival/${proof}$`));
});

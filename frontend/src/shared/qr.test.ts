/** Step 2D.3: real QR codes, generated in the browser, nothing fetched from anywhere. */
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { printSheetSvg, qrModules } from './qr';

describe('QR codes', () => {
  it('are real QR codes: square, with the three finder patterns', () => {
    const m = qrModules('https://app.tiko.test/q/abcdefghjkmnpqrstuvw');
    const n = m.length;
    expect(n).toBeGreaterThanOrEqual(21);
    expect((n - 17) % 4).toBe(0); // version 1-40: 21, 25, 29... modules
    m.forEach(row => expect(row).toHaveLength(n));
    // a finder pattern: 7x7 dark ring, light ring, 3x3 dark center
    for (const [r, c] of [[0, 0], [0, n - 7], [n - 7, 0]]) {
      for (let i = 0; i < 7; i++) {
        expect(m[r][c + i]).toBe(true);
        expect(m[r + 6][c + i]).toBe(true);
        expect(m[r + i][c]).toBe(true);
        expect(m[r + i][c + 6]).toBe(true);
      }
      expect(m[r + 1][c + 1]).toBe(false);
      expect(m[r + 3][c + 3]).toBe(true);
    }
  });

  it('the same address always gives the same code, another address another code', () => {
    expect(qrModules('https://x.test/q/a')).toEqual(qrModules('https://x.test/q/a'));
    expect(qrModules('https://x.test/q/a')).not.toEqual(qrModules('https://x.test/q/b'));
  });

  it('the print sheet is a self-contained A4 SVG: no image, script or link to load', () => {
    const svg = printSheetSvg({ queueName: 'Accueil <A>', siteName: 'Centre & Co', url: 'https://app.tiko.test/q/code', title: 'T', hint: 'H' });
    expect(svg).toContain('width="210mm"');
    expect(svg).toContain('Accueil &lt;A&gt;');
    expect(svg).toContain('Centre &amp; Co');
    expect(svg).not.toMatch(/<image|<script|href=/);
  });

  it('the placeholder is gone and no QR service is called', () => {
    for (const file of ['../org/Queues.tsx', '../org/Dashboard.tsx', './ui.tsx', './qr.tsx']) {
      const text = readFileSync(new URL(file, import.meta.url), 'utf8');
      expect(text, file).not.toMatch(/QrPlaceholder|api\.qrserver|chart\.googleapis|quickchart/);
    }
  });
});

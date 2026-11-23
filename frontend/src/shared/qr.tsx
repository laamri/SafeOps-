/**
 * Real, scannable QR codes, generated in the browser (qrcode-generator, no external service). A
 * queue's QR code carries the address of its public page, /q/<public code>: a random code that
 * identifies one queue of one site, never an organization or site id.
 */
import qrcode from 'qrcode-generator';

/** The public page a QR code opens. VITE_PUBLIC_APP_URL overrides the address the app is served from. */
export function publicQueueUrl(code: string): string {
  const base = (import.meta.env.VITE_PUBLIC_APP_URL as string | undefined) || window.location.origin;
  return `${base.replace(/\/$/, '')}/q/${encodeURIComponent(code)}`;
}

/** The modules of the QR code (error correction M: still readable with a small stain or fold). */
export function qrModules(text: string): boolean[][] {
  const qr = qrcode(0, 'M');
  qr.addData(text);
  qr.make();
  const n = qr.getModuleCount();
  return Array.from({ length: n }, (_, row) => Array.from({ length: n }, (_, col) => qr.isDark(row, col)));
}

/** One SVG path for all dark modules, in a (n + 8) unit square with the 4-module quiet zone. */
function qrPath(modules: boolean[][]): string {
  let d = '';
  modules.forEach((row, y) => row.forEach((dark, x) => { if (dark) d += `M${x + 4} ${y + 4}h1v1h-1z`; }));
  return d;
}

export function QrCode({ value, size = 120, label }: { value: string; size?: number; label?: string }) {
  const modules = qrModules(value);
  const n = modules.length + 8;
  return (
    <svg className="qr-code" viewBox={`0 0 ${n} ${n}`} width={size} height={size} role="img" aria-label={label ?? value} shapeRendering="crispEdges">
      <rect width={n} height={n} fill="#fff" />
      <path d={qrPath(modules)} fill="#000" />
    </svg>
  );
}

const escapeXml = (s: string) => s.replace(/[<>&'"]/g, c => ({ '<': '&lt;', '>': '&gt;', '&': '&amp;', "'": '&apos;', '"': '&quot;' }[c]!));

/** An A4 sheet (mm) to print and stick at the entrance: the queue, the site, the QR code and its address. */
export function printSheetSvg(input: { queueName: string; siteName: string; url: string; title: string; hint: string }): string {
  const modules = qrModules(input.url);
  const n = modules.length + 8;
  const qrSize = 150;
  const x = (210 - qrSize) / 2;
  return `<?xml version="1.0" encoding="UTF-8"?>
<svg xmlns="http://www.w3.org/2000/svg" width="210mm" height="297mm" viewBox="0 0 210 297">
  <rect width="210" height="297" fill="#fff"/>
  <text x="105" y="40" text-anchor="middle" font-family="Helvetica, Arial, sans-serif" font-size="9" font-weight="700" fill="#0f172a">${escapeXml(input.title)}</text>
  <text x="105" y="56" text-anchor="middle" font-family="Helvetica, Arial, sans-serif" font-size="13" font-weight="700" fill="#0f766e">${escapeXml(input.queueName)}</text>
  <text x="105" y="66" text-anchor="middle" font-family="Helvetica, Arial, sans-serif" font-size="6" fill="#334155">${escapeXml(input.siteName)}</text>
  <svg x="${x}" y="80" width="${qrSize}" height="${qrSize}" viewBox="0 0 ${n} ${n}" shape-rendering="crispEdges">
    <rect width="${n}" height="${n}" fill="#fff"/>
    <path d="${qrPath(modules)}" fill="#000"/>
  </svg>
  <text x="105" y="246" text-anchor="middle" font-family="Helvetica, Arial, sans-serif" font-size="5.5" fill="#0f172a">${escapeXml(input.hint)}</text>
  <text x="105" y="258" text-anchor="middle" font-family="Courier New, monospace" font-size="3.6" fill="#475569">${escapeXml(input.url)}</text>
</svg>`;
}

export function downloadFile(filename: string, text: string, type: string) {
  const url = URL.createObjectURL(new Blob([text], { type }));
  const link = document.createElement('a');
  link.href = url;
  link.download = filename;
  link.click();
  URL.revokeObjectURL(url);
}

/** Prints the sheet from a hidden frame (no pop-up, no external service). */
export function printSvg(svg: string, title: string) {
  const frame = document.createElement('iframe');
  frame.style.position = 'fixed';
  frame.style.width = '0';
  frame.style.height = '0';
  frame.style.border = '0';
  frame.setAttribute('aria-hidden', 'true');
  document.body.appendChild(frame);
  const doc = frame.contentDocument!;
  doc.open();
  doc.write(`<!doctype html><html><head><meta charset="utf-8"><title>${escapeXml(title)}</title>
<style>@page { size: A4; margin: 0 } html, body { margin: 0 } svg { display: block; width: 210mm; height: 297mm }</style></head>
<body>${svg.replace(/^<\?xml[^>]*>\s*/, '')}</body></html>`);
  doc.close();
  setTimeout(() => {
    frame.contentWindow?.focus();
    frame.contentWindow?.print();
    setTimeout(() => frame.remove(), 1000);
  }, 100);
}

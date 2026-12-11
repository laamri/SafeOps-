/**
 * The proof carried by an entrance QR code: `<address of the organization>/arrival/<proof>`.
 * Read from a scan or a pasted link. The origin is not trusted for navigation: the app only keeps
 * the proof and stays on the address it is open at; the server checks the proof itself.
 */
export function arrivalProof(value: string, origin: string): string | undefined {
  let url: URL;
  try {
    url = new URL(value.trim(), origin);
  } catch {
    return undefined;
  }
  if (url.protocol !== 'https:' && url.protocol !== 'http:') return undefined;
  return /^\/arrival\/([A-Za-z0-9_.-]{10,140})\/?$/.exec(url.pathname)?.[1];
}

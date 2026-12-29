import { describe, expect, it } from 'vitest';
import { onPortal } from './tenant-host';

describe('onPortal', () => {
  it('recognizes the portal on its public address', () => {
    expect(onPortal('maw3id.lat', 'maw3id.lat')).toBe(true);
  });
  it('keeps the addresses of organizations apart', () => {
    expect(onPortal('fit.maw3id.lat', 'maw3id.lat')).toBe(false);
    expect(onPortal('rendezvous.clinique.ma', 'maw3id.lat')).toBe(false);
  });
  it('always accepts the local addresses, and nothing else when no portal is configured', () => {
    expect(onPortal('localhost', 'maw3id.lat')).toBe(true);
    expect(onPortal('127.0.0.1', '')).toBe(true);
    expect(onPortal('maw3id.lat', '')).toBe(false);
    expect(onPortal('', '')).toBe(false);
  });
});

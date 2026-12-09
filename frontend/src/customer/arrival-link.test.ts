import { describe, expect, it } from 'vitest';
import { arrivalProof } from './arrival-link';

const here = 'http://deco.localhost:3000';
const proof = 'AbC123_-.xyz0987654321';

describe('arrivalProof', () => {
  it('reads the proof of a link to this address', () => {
    expect(arrivalProof(`${here}/arrival/${proof}`, here)).toBe(proof);
  });
  it('reads the proof of a QR code printed with another address of the organization', () => {
    expect(arrivalProof(`https://rdv.deco.ma/arrival/${proof}/`, here)).toBe(proof);
  });
  it('reads a pasted path', () => {
    expect(arrivalProof(`  /arrival/${proof} `, here)).toBe(proof);
  });
  it('refuses what is not an entrance code', () => {
    expect(arrivalProof('https://example.com/', here)).toBeUndefined();
    expect(arrivalProof(`${here}/ticket/${proof}`, here)).toBeUndefined();
    expect(arrivalProof(`${here}/arrival/short`, here)).toBeUndefined();
    expect(arrivalProof(`javascript:alert(1)//arrival/${proof}`, here)).toBeUndefined();
    expect(arrivalProof('http://[bad', here)).toBeUndefined();
  });
});

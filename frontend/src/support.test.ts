/** Step 2D.5: the provider opens an organization with a support grant; the choice is sent from the organization space only. */
import { afterEach, describe, expect, it } from 'vitest';
import { leaveSupport, openAsSupport, supportHeader, supportOrganization } from './support';

const store = new Map<string, string>();
(globalThis as unknown as { sessionStorage: Storage }).sessionStorage = {
  getItem: k => store.get(k) ?? null, setItem: (k, v) => { store.set(k, v); }, removeItem: k => { store.delete(k); },
  clear: () => store.clear(), key: () => null, length: 0,
};

afterEach(() => leaveSupport());

describe('support access from the console', () => {
  it('no choice, no header', () => {
    expect(supportOrganization()).toBeNull();
    expect(supportHeader('/app/dashboard')).toEqual({});
  });

  it('the chosen organization is asked on the organization space only, never on the console', () => {
    openAsSupport({ id: 'org-1', name: 'Clinique' });
    expect(supportHeader('/app/dashboard')).toEqual({ 'X-Tiko-Organization': 'org-1' });
    expect(supportHeader('/platform/organizations')).toEqual({});
    expect(supportHeader('/q/abc')).toEqual({});
    leaveSupport();
    expect(supportHeader('/app/dashboard')).toEqual({});
  });
});

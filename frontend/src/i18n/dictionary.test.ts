/**
 * Fix 5 and fix 4: error and audit codes and the dictionary match exactly.
 * ALREADY_WAITING is removed: customers have no account, so the server cannot know "you already
 * hold a ticket"; the code had no use.
 */
import { describe, expect, it } from 'vitest';
import { AUDIT_CODES, ERROR_CODES } from '../api';
import { fr } from './fr';

const keys = Object.keys(fr);

describe('error codes', () => {
  it('ALREADY_WAITING is gone, from the codes and from the dictionary', () => {
    expect(ERROR_CODES).not.toContain('ALREADY_WAITING');
    expect(keys).not.toContain('error.ALREADY_WAITING');
  });

  it('every error code has a sentence, and every error sentence belongs to a code', () => {
    for (const code of ERROR_CODES) expect(keys).toContain(`error.${code}`);
    const orphans = keys
      .filter(k => k.startsWith('error.') && !k.startsWith('error.boundary.') && k !== 'error.unknown')
      .filter(k => !(ERROR_CODES as readonly string[]).includes(k.slice('error.'.length)));
    expect(orphans).toEqual([]);
  });
});

describe('audit codes', () => {
  it('every audit code has a sentence, and every audit sentence belongs to a code', () => {
    for (const code of AUDIT_CODES) expect(keys).toContain(`audit.${code}`);
    const orphans = keys.filter(k => k.startsWith('audit.')).filter(k => !(AUDIT_CODES as readonly string[]).includes(k.slice('audit.'.length)));
    expect(orphans).toEqual([]);
  });
});

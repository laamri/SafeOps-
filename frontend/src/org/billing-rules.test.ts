/** Fix 3: "Payer maintenant" is hidden when the suspension reason is MANUAL. */
import { describe, expect, it } from 'vitest';
import { canChangePlan, canPayNow } from './billing-rules';

describe('canPayNow', () => {
  it.each([
    ['PAST_DUE', null, true],
    ['SUSPENDED', 'UNPAID', true],
    ['SUSPENDED', 'MANUAL', false],
    ['ACTIVE', null, false],
    ['PENDING_PAYMENT', null, false],
    ['CANCELLED', null, false],
  ] as const)('%s / %s → %s', (status, suspensionReason, expected) => {
    expect(canPayNow({ status, suspensionReason })).toBe(expected);
  });
});

describe('canChangePlan', () => {
  it('is false only while PAST_DUE or SUSPENDED', () => {
    expect(canChangePlan({ status: 'ACTIVE' })).toBe(true);
    expect(canChangePlan({ status: 'PAST_DUE' })).toBe(false);
    expect(canChangePlan({ status: 'SUSPENDED' })).toBe(false);
  });
});

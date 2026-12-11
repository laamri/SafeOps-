import type { Organization } from '../api';

/**
 * "Payer maintenant" is offered only when a payment can bring the organization back:
 * a late payment, or a suspension for non-payment. A MANUAL suspension is lifted only by the
 * platform, so the button is hidden there.
 */
export function canPayNow(org: Pick<Organization, 'status' | 'suspensionReason'>): boolean {
  if (org.status === 'PAST_DUE') return true;
  return org.status === 'SUSPENDED' && org.suspensionReason !== 'MANUAL';
}

/** No plan change at all while a payment is late or the organization is suspended. */
export function canChangePlan(org: Pick<Organization, 'status'>): boolean {
  return org.status !== 'PAST_DUE' && org.status !== 'SUSPENDED';
}

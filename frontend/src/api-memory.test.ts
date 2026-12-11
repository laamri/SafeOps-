/**
 * Fix 1: a scheduled downgrade is applied on the due date (daily job) or when the payment is
 * confirmed; over the new limits the ORG_ADMIN chooses what stays active, the rest is read-only,
 * nothing is deleted; no plan change at all while PAST_DUE or SUSPENDED.
 * The example organization: plan PRO, 2 sites (s_center, s_maarif), 4 active staff, due 2026-12-01.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { prototypeStore as api } from './api';
import { at, ok, refused } from './test-helpers';

beforeEach(async () => {
  vi.useFakeTimers();
  at('2026-11-21T10:00:00Z');
  await ok(api.prototype.reset());
});
afterEach(() => { vi.useRealTimers(); });

const org = async () => (await ok(api.session())).org;
const readOnlySites = async () => (await ok(api.sites())).filter(s => s.readOnly).map(s => s.id);

describe('scheduled downgrade', () => {
  it('waits for the due date, then the daily job applies it before checking payment', async () => {
    const change = await ok(api.changePlan('ESSENTIEL'));
    expect(change).toEqual({ effective: 'NEXT_DUE_DATE', plan: 'ESSENTIEL', date: '2026-12-01' });
    expect((await org()).plan).toBe('PRO');

    await ok(api.prototype.runDailyJob('today'));
    expect((await org()).plan).toBe('PRO');

    await ok(api.prototype.runDailyJob('dueDate'));
    const after = await org();
    expect(after.plan).toBe('ESSENTIEL');
    expect(after.pendingPlan).toBeNull();
    expect(after.status).toBe('PAST_DUE'); // not paid: the late status comes after the plan change
    expect(after.selectionRequired).toBe(true);
  });

  it('over the new limits keeps a default selection, makes the rest read-only and deletes nothing', async () => {
    await ok(api.changePlan('ESSENTIEL'));
    await ok(api.prototype.runDailyJob('dueDate'));

    const sites = await ok(api.sites());
    expect(sites).toHaveLength(2);                       // nothing deleted
    expect(await readOnlySites()).toEqual(['s_maarif']); // Essentiel: 1 site
    const staff = await ok(api.staff());
    expect(staff).toHaveLength(4);                       // nothing deleted
    expect(staff.filter(s => !s.readOnly)).toHaveLength(3); // Essentiel: 3 staff
    expect(staff.find(s => s.you)?.readOnly).toBe(false);

    // read-only site: closed to customers, no writes, still readable
    expect((await ok(api.publicQueue('r9d4wh'))).available).toBe(false);
    expect(await refused(api.takeTicket('r9d4wh', 'Test'))).toBe('SERVICE_UNAVAILABLE');
    expect(await refused(api.callNext('q_c'))).toBe('READ_ONLY');
    expect((await ok(api.counter('q_c'))).readOnly).toBe(true);
  });

  it('lets the admin choose within the limits, and keeps the admin active', async () => {
    await ok(api.changePlan('ESSENTIEL'));
    await ok(api.prototype.runDailyJob('dueDate'));

    expect(await refused(api.confirmChoice(['s_center', 's_maarif'], ['u_you']))).toBe('PLAN_LIMIT');
    expect(await refused(api.confirmChoice(['s_maarif'], ['u_you', 'u_admin', 'u_manager', 'u_agent']))).toBe('PLAN_LIMIT');
    expect(await refused(api.confirmChoice(['s_maarif'], ['u_admin']))).toBe('INVALID'); // you must stay active

    const choice = await ok(api.confirmChoice(['s_maarif'], ['u_you', 'u_manager', 'u_agent']));
    expect(choice.required).toBe(false);
    expect(await readOnlySites()).toEqual(['s_center']);
    expect((await ok(api.staff())).find(s => s.id === 'u_admin')?.readOnly).toBe(true);
    expect((await ok(api.publicQueue('r9d4wh'))).available).toBe(true);
    expect((await org()).selectionRequired).toBe(false);
  });

  it('is applied when the payment is confirmed on or after the due date', async () => {
    await ok(api.changePlan('ESSENTIEL'));
    await ok(api.prototype.setScenario({ status: 'PAST_DUE' }));
    expect((await org()).plan).toBe('PRO');

    at('2026-12-01T09:00:00Z');
    await ok(api.payNow());
    await vi.advanceTimersByTimeAsync(3000); // the signed webhook arrives
    const after = await org();
    expect(after.status).toBe('ACTIVE');
    expect(after.plan).toBe('ESSENTIEL');
    expect(after.dueDate).toBe('2027-01-01');
    expect(after.selectionRequired).toBe(true);
  });

  it('is not applied by a payment made before the due date', async () => {
    await ok(api.changePlan('ESSENTIEL'));
    await ok(api.prototype.setScenario({ status: 'PAST_DUE' }));
    at('2026-11-25T09:00:00Z');
    await ok(api.payNow());
    await vi.advanceTimersByTimeAsync(3000);
    const after = await org();
    expect(after.status).toBe('ACTIVE');
    expect(after.plan).toBe('PRO');
    expect(after.pendingPlan).toBe('ESSENTIEL');
  });

  it('an upgrade brings read-only sites and staff back', async () => {
    await ok(api.changePlan('ESSENTIEL'));
    await ok(api.prototype.runDailyJob('dueDate'));
    await ok(api.prototype.setScenario({ status: 'ACTIVE' }));
    await ok(api.changePlan('PRO'));
    expect(await readOnlySites()).toEqual([]);
    expect((await ok(api.staff())).every(s => !s.readOnly)).toBe(true);
    expect((await org()).selectionRequired).toBe(false);
  });
});

describe('no plan change while PAST_DUE or SUSPENDED', () => {
  it('refuses upgrades and downgrades, also from the prototype panel', async () => {
    await ok(api.prototype.setScenario({ status: 'PAST_DUE' }));
    expect(await refused(api.changePlan('MULTI_SITES'))).toBe('PLAN_CHANGE_BLOCKED');
    expect(await refused(api.changePlan('ESSENTIEL'))).toBe('PLAN_CHANGE_BLOCKED');
    expect(await refused(api.prototype.setScenario({ plan: 'ESSENTIEL' }))).toBe('PLAN_CHANGE_BLOCKED');

    await ok(api.prototype.setScenario({ status: 'SUSPENDED' }));
    expect(await refused(api.changePlan('MULTI_SITES'))).toBe('PLAN_CHANGE_BLOCKED');
  });

  it('keeps a scheduled downgrade waiting while the organization is late or suspended', async () => {
    await ok(api.changePlan('ESSENTIEL'));
    await ok(api.prototype.setScenario({ status: 'PAST_DUE' }));
    await ok(api.prototype.runDailyJob('dueDatePlus3'));
    const after = await org();
    expect(after.status).toBe('SUSPENDED');
    expect(after.plan).toBe('PRO');
    expect(after.pendingPlan).toBe('ESSENTIEL');
  });
});

describe('audit log uses codes (fix 4)', () => {
  it('records a refused transition with the TRANSITION_REFUSED code', async () => {
    await ok(api.prototype.setScenario({ role: 'SUPER_ADMIN' }));
    await ok(api.platformCancel('org_example'));
    expect(await refused(api.platformSuspend('org_example'))).toBe('TRANSITION_REFUSED');
    const entries = await ok(api.platformAudit());
    expect(entries[0].code).toBe('TRANSITION_REFUSED');
    expect(entries.every(e => typeof e.code === 'string' && !('action' in e))).toBe(true);
  });
});

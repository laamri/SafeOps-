/**
 * Step 2A.6, then 2C.7: the screens that use the real backend have one path only (no flag) and no
 * PROTOTYPE label. Since 2C nothing of the organization space or of the platform console is "not
 * connected": plans, modules and limits are decided by the server, which the screens follow.
 */
import { readFileSync, readdirSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { ERROR_CODES, api } from './api';
import * as server from './api-server';

const source = (file: string) => readFileSync(new URL(file, import.meta.url), 'utf8');

describe('the organization space, the signup, the platform console and the customer pages use the real backend', () => {
  it('every connected call is the server implementation', () => {
    const connected = ['plans', 'session', 'sites', 'createSite', 'updateSite', 'queues', 'createQueue', 'updateQueue', 'deleteQueue',
      'counter', 'setQueueOpen', 'callNext', 'served', 'noShow', 'siteAppointments', 'completeAppointment', 'noShowAppointment', 'exportAppointments',
      'staff', 'inviteStaff', 'setStaffActive', 'changeStaffRole', 'removeStaff', 'checkout', 'pay', 'onboarding',
      'transferTicket', 'exportTickets', 'stats', 'fullStats', 'audit', 'fullExport', 'supportGrants', 'grantSupport', 'revokeSupport',
      'billing', 'previewPlanChange', 'changePlan', 'setCancellation', 'downgradeChoice', 'confirmChoice', 'payNow',
      'platformMe', 'organizations', 'platformAudit', 'platformSuspend', 'platformLift', 'paymentsToReview', 'resolvePaymentReview',
      'publicQueue', 'takeTicket', 'ticket', 'cancelTicket', 'bookingSlots', 'bookAppointment', 'appointmentByToken', 'appointmentSlots',
      'cancelAppointment', 'moveAppointment'] as const;
    for (const name of connected) expect(api[name], name).toBe((server as Record<string, unknown>)[name]);
    expect(api.signup).toBe(server.signupDraft);
    expect(api.signupAccount).toBe(server.signupAccount);
  });

  it('no PROTOTYPE label and no prototype store on the connected screens', () => {
    for (const file of ['./org/OrgSpace.tsx', './org/Dashboard.tsx', './org/Sites.tsx', './org/Team.tsx', './org/Queues.tsx',
      './org/Counter.tsx', './org/Appointments.tsx', './org/Plan.tsx', './org/Stats.tsx', './org/Audit.tsx', './org/DataAndSupport.tsx',
      './org/DowngradeChoice.tsx', './billing/FakeCheckout.tsx', './org/StaffLogin.tsx', './signup/Signup.tsx', './platform/PlatformConsole.tsx',
      './customer/CustomerPages.tsx']) {
      const text = source(file);
      expect(text, file).not.toMatch(/PrototypeTag|api\.prototype|api-memory|prototypeStore|NOT_CONNECTED|NotConnected/);
    }
  });

  it('nothing is left "not connected"', () => {
    expect(ERROR_CODES as readonly string[]).not.toContain('NOT_CONNECTED');
  });

  it('a module the plan lacks is not decided by the browser: the export and the transfer always ask the server', () => {
    const code = source('./api-server.ts').replace(/\/\*[\s\S]*?\*\/|\/\/.*$/gm, '');
    expect(code).not.toMatch(/canExport|'MODULE_LOCKED'/);
  });

  it('the customer pages send only the code or the token they were given, never an organization or a site', () => {
    const code = source('./api-server.ts');
    const publicPart = code.slice(code.indexOf('// ---------------------------------------------------------------- customers (no account)'));
    expect(publicPart).not.toMatch(/organizationId|siteId|X-Tiko-Organization/);
    expect(publicPart).toMatch(/auth: false/);
  });

  it('the build contains no demo data: no prototype store, no scenario panel, no example records', () => {
    const root = new URL('.', import.meta.url);
    const files = (readdirSync(root, { recursive: true }) as string[]).filter(f => /\.(ts|tsx)$/.test(f) && !f.endsWith('.test.ts'));
    expect(files).not.toContain('api-memory.ts');
    for (const f of files) {
      const text = readFileSync(new URL(f, root), 'utf8');
      expect(text, f).not.toMatch(/api-memory|ScenarioSwitcher|PrototypeTag|exemple-lien|org_example|Leila F\.|k7p2xq/);
    }
  });
});

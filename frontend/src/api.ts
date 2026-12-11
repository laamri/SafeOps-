/**
 * THE api layer. Every screen gets its data from this file, and only from this file.
 *
 * The organization space and the signup talk to the real backend (./api-server.ts, through the
 * api-gateway): signup, sign-in, organization, sites, staff, queues, the counter and the staff
 * side of appointments. There is no switch: that path is always the real one.
 *
 * Since step 2C the platform console (provider: organizations, global audit, payments to
 * review) is on the real backend as well. Plans, modules and limits are decided by the SERVER:
 * the screens show a locked badge or a limit, and the server refuses the same thing again (403
 * MODULE_LOCKED, 409 PLAN_LIMIT), with the code the screens translate.
 *
 * Only the public customer pages still run on the in-memory PROTOTYPE store (./api-memory.ts),
 * and say so on screen.
 * The types and the error codes are the contract the screens rely on.
 */
import * as memory from './api-memory';
import * as server from './api-server';
import { onServerChange } from './http';

// ---------------------------------------------------------------- reference data

export type OrgType = 'clinic' | 'agency' | 'counter';
export const ORG_TYPES: OrgType[] = ['clinic', 'agency', 'counter'];

export type PlanCode = 'ESSENTIEL' | 'PRO' | 'MULTI_SITES';
export const PLAN_CODES: PlanCode[] = ['ESSENTIEL', 'PRO', 'MULTI_SITES'];

/** Optional modules. Queues and appointments are in every plan. SMS is in none yet ("not active"). */
export type ModuleCode = 'MANAGER_ROLE' | 'TICKET_TRANSFER' | 'BRANDING' | 'EXPORT' | 'REMINDERS' | 'FULL_STATS' | 'AUDIT' | 'SMS';
export const OPTIONAL_MODULES: ModuleCode[] = ['MANAGER_ROLE', 'TICKET_TRANSFER', 'BRANDING', 'EXPORT', 'REMINDERS', 'FULL_STATS', 'AUDIT', 'SMS'];

/** One row of the plan table. Limits are provisional: they live in data, never in screen code. */
export type Plan = {
  code: PlanCode;
  rank: number;
  maxSites: number | null; // null = unlimited
  maxStaff: number | null;
  modules: ModuleCode[];
  /** Price is not decided yet: null means "to be confirmed". */
  monthlyPrice: number | null;
};

export type OrgStatus = 'PENDING_PAYMENT' | 'ACTIVE' | 'PAST_DUE' | 'SUSPENDED' | 'CANCELLED';
export const ORG_STATUSES: OrgStatus[] = ['PENDING_PAYMENT', 'ACTIVE', 'PAST_DUE', 'SUSPENDED', 'CANCELLED'];
export type SuspensionReason = 'UNPAID' | 'MANUAL';

export type Role = 'AGENT' | 'MANAGER' | 'ORG_ADMIN' | 'SUPER_ADMIN' | 'SUPPORT';
export const ROLES: Role[] = ['AGENT', 'MANAGER', 'ORG_ADMIN', 'SUPER_ADMIN', 'SUPPORT'];

// ---------------------------------------------------------------- organization space

export type Organization = {
  id: string;
  name: string;
  type: OrgType;
  plan: PlanCode;
  /** Downgrade waiting for the next due date. */
  pendingPlan: PlanCode | null;
  status: OrgStatus;
  suspensionReason: SuspensionReason | null;
  /** ISO date (yyyy-mm-dd) of the next payment. */
  dueDate: string | null;
  createdAt: string;
  /** After a downgrade over the new limits: the ORG_ADMIN must choose what stays active. */
  selectionRequired: boolean;
};

export type Site = {
  id: string; orgId: string; name: string; city: string; address: string;
  shortName: string; color: string; tint: string; opensAt: string; closesAt: string;
  /** Kept after a downgrade but not active: visible, no writes, closed to customers. */
  readOnly: boolean;
};
export type SiteInput = Pick<Site, 'name' | 'city' | 'address' | 'shortName' | 'opensAt' | 'closesAt'> & { color?: string; tint?: string };

export type Queue = {
  id: string; siteId: string; name: string; prefix: string; counter: string;
  avgServiceMinutes: number; open: boolean;
  /** Random code printed in the QR. The organization and site are derived from it on the server. */
  publicCode: string;
  waiting: number; estimatedWaitMinutes: number;
};
export type QueueInput = Pick<Queue, 'name' | 'prefix' | 'counter' | 'avgServiceMinutes'>;

export type { LiveAppointment, LiveQueue, LiveTicket, WeeklyHours } from './api-server';

export type TicketStatus = 'WAITING' | 'CALLED' | 'IN_SERVICE' | 'SERVED' | 'NO_SHOW' | 'CANCELLED';
export type Ticket = {
  id: string; code: string; status: TicketStatus; queueId: string; queueName: string; counter: string;
  siteId: string; siteName: string; shortName: string; color: string; tint: string; orgType: OrgType;
  customerName: string; position: number; estimatedWaitMinutes: number; createdAt: string; calledAt: string | null;
  /** True when the organization is not active: the ticket can be read, not changed. */
  readOnly: boolean;
};
export type Counter = { queue: Queue; current: Ticket | null; waiting: Ticket[]; otherQueues: Queue[]; readOnly: boolean };

export type AppointmentStatus = 'BOOKED' | 'CANCELLED' | 'COMPLETED' | 'NO_SHOW';
export type Appointment = {
  id: string; siteId: string; siteName: string; queueId: string; queueName: string;
  startsAt: string; reason: string; customerName: string; email: string; status: AppointmentStatus;
  orgType: OrgType; readOnly: boolean;
};

export type StaffMember = { id: string; name: string; email: string; role: Role; siteIds: string[]; active: boolean; readOnly: boolean; you: boolean };
export type StaffInput = { name: string; email: string; role: Role; siteIds: string[] };

/** What happened, as a stable code. The sentence shown comes from the dictionary (audit.<code>). */
export const AUDIT_CODES = [
  'ORG_CREATED', 'PAYMENT_RECEIVED', 'STRIPE_EVENT_IGNORED', 'STATUS_CHANGED', 'STATUS_FORCED', 'TRANSITION_REFUSED',
  'SUSPENSION_REASON_CHANGED', 'SITE_CREATED', 'SITE_UPDATED', 'STAFF_INVITED', 'STAFF_DEACTIVATED', 'STAFF_REACTIVATED',
  'PLAN_UPGRADED', 'PLAN_DOWNGRADE_SCHEDULED', 'PLAN_DOWNGRADE_APPLIED', 'SELECTION_REQUIRED', 'SELECTION_CONFIRMED',
  // written by the real backend
  'EMAIL_VERIFIED', 'STAFF_ROLE_CHANGED', 'STAFF_REMOVED', 'CANCELLATION_SCHEDULED', 'CANCELLATION_WITHDRAWN', 'ORG_PURGED',
  'PAYMENT_TO_REVIEW', 'PAYMENT_REVIEWED', 'GRACE_EXTENDED', 'SUPER_ADMIN_CREATED',
  'SUPPORT_ACCESS_GRANTED', 'SUPPORT_ACCESS_REVOKED', 'SUPPORT_ACCESS_USED',
] as const;
export type AuditCode = (typeof AUDIT_CODES)[number];
export type AuditEntry = { id: string; at: string; actor: string; code: AuditCode; detail: string };
/** Filters of the audit log, applied by the server. Dates are local days (yyyy-mm-dd, Casablanca). */
export type AuditQuery = { organization?: string; actor?: string; code?: string; from?: string; to?: string };

/** Simple statistics (every plan): today, as the server counts it. */
export type SimpleStats = { day: string; waiting: number; servedToday: number; noShowToday: number; cancelledToday: number; ticketsToday: number };
/** Full statistics (FULL_STATS module): per day and per queue over a period. */
export type FullStats = {
  from: string; to: string; busiestHour: number | null;
  days: { day: string; tickets: number; served: number; noShow: number; cancelled: number; averageWaitMinutes: number | null }[];
  queues: { queueId: number; queueName: string; tickets: number; served: number; averageWaitMinutes: number | null }[];
};

/** Support access granted by the ORG_ADMIN to the provider: expires, can be revoked, every use is audited. */
export type SupportGrant = { id: string; grantedAt: string; grantedBy: string; expiresAt: string; revokedAt: string | null; revokedBy: string | null; active: boolean; uses: number };

/** The banner every member sees, computed by the server: D-2 warning, or PAST_DUE with the suspension day. */
export type BillingNotice = { notice: 'NONE' | 'DUE_SOON' | 'PAST_DUE'; dueDate: string | null; suspendOn: string | null };

export type Session = {
  user: { name: string; initials: string; role: Role; siteIds: string[]; readOnly: boolean };
  org: Organization;
  plan: Plan;
  billing: BillingNotice;
};

/** Amounts in centimes of MAD; null while the plan price is not decided. */
export type Invoice = {
  id: string; number: string; kind: 'FIRST_MONTH' | 'MONTHLY' | 'UPGRADE'; plan: PlanCode;
  periodStart: string; periodEnd: string; amountMinor: number | null; currency: string; dueDate: string;
  status: 'OPEN' | 'PAID' | 'VOID'; issuedAt: string; paidAt: string | null;
};

/** The organization's billing (ORG_ADMIN), as the server computes it. */
export type BillingOverview = {
  plan: PlanCode; pendingPlan: PlanCode | null; pendingFrom: string | null; status: OrgStatus; suspensionReason: SuspensionReason | null;
  dueDate: string | null; cancelAtPeriodEnd: boolean; cancelledOn: string | null; selectionRequired: boolean;
  canPay: boolean; canChangePlan: boolean; notice: BillingNotice; invoices: Invoice[]; provider: 'FAKE' | 'STRIPE';
};

/** servedToday is null when the server does not count it (yet). */
export type ServiceDefinition = {
  id: string; code: string; name: string; description: string; prefix: string;
  durationMinutes: number; appointmentEnabled: boolean; walkInEnabled: boolean; active: boolean; queueCode: string | null;
} & ResourceHours;
export type ResourceHours = { opensAt?: string | null; closesAt?: string | null };
export type CounterDefinition = { id: string; code: string; name: string; active: boolean; maintenance: boolean; serviceIds: string[] } & ResourceHours;
export type CounterLinks = { counterId: string; previous: string[]; desired: string[] };
export type DeskTicket = { id: string; code: string; serviceName: string; customerName?: string; status: TicketStatus; serviceStartedAt?: string; callExpiresAt?: string };
export type AgentDesk = { state: 'CLOSED' | 'AVAILABLE' | 'RESERVED' | 'BUSY' | 'PAUSED' | 'UNAVAILABLE'; counterId: string | null; current: DeskTicket | null; queues: Queue[]; history: DeskTicket[]; checkedAt: string };
export type OccupiedCounter = { queueId: number; counterId: string | null; serviceName: string; code: string; status: 'CALLED' | 'IN_SERVICE'; calledAt?: string; serviceStartedAt?: string };
export type CounterStation = Omit<CounterDefinition, 'serviceIds'> & { queueIds: number[]; serviceIds: string[] };
export type AgentAssignments = { serviceIds: string[]; counterIds: string[] };
export type WorkspaceAgent = { id: string; name: string; active: boolean; assignments: AgentAssignments };

export type WorkspaceSettings = {
  name: string; logoUrl: string; color: string; contactEmail: string;
  contactPhone: string; address: string; opensAt: string; closesAt: string; tenantSlug: string;
};

export type Dashboard = { waiting: number; servedToday: number | null; appointmentsToday: number; openQueues: number };

/** amountMinor: the pro rata charged now (upgrade), or the new monthly price (downgrade); null = to be confirmed. */
export type PlanChange = { effective: 'NOW' | 'NEXT_DUE_DATE'; plan: PlanCode; date: string; amountMinor?: number | null };

/** After a downgrade: which sites and staff stay active within the new limits. */
export type DowngradeChoice = {
  required: boolean; plan: PlanCode; maxSites: number | null; maxStaff: number | null;
  sites: { id: string; name: string; readOnly: boolean }[];
  staff: { id: string; name: string; role: Role; readOnly: boolean; you: boolean }[];
};

// ---------------------------------------------------------------- public (customers, no account)

export type PublicQueue = {
  code: string; available: boolean; orgType: OrgType;
  queueName: string; open: boolean; waiting: number; estimatedWaitMinutes: number;
  siteName: string; city: string; address: string; shortName: string; color: string; tint: string;
  opensAt: string; closesAt: string;
};
export type BookingInput = { email: string; name: string; startsAt: string; reason: string };
export type Booking = { appointment: Appointment; manageLink: string };

// ---------------------------------------------------------------- signup

export type SignupDraft = {
  type: OrgType | null; plan: PlanCode | null;
  orgName: string; adminName: string; email: string;
  emailVerified: boolean; orgId: string | null; onboarded: boolean;
  /** The organization's status once the account exists (PENDING_PAYMENT until paid). */
  status?: OrgStatus | null;
};
export type Checkout = {
  plan: PlanCode; monthlyPrice: number | null;
  periodStart: string; periodEnd: string; days: number; daysInMonth: number;
  nextFullPayment: string;
};
export type OnboardingInput = { siteName: string; city: string; address: string; queueName: string; prefix: string; inviteEmail: string };

// ---------------------------------------------------------------- platform console

export type PlatformOrg = Organization & { sites: number; staff: number };
export type PlatformAuditEntry = AuditEntry & { orgId: string; orgName: string };
/** A provider event ignored as stale: maybe a real payment, a human checks it. */
export type PaymentToReview = { eventId: string; organizationId: string; organizationName: string; eventCreatedAt: string; receivedAt: string; paymentId: string | null; amountMinor: number | null; paymentStatus: string | null };

// ---------------------------------------------------------------- prototype controls

export type Scenario = { plan: PlanCode; status: OrgStatus; suspensionReason: SuspensionReason | null; role: Role; orgType: OrgType };

// ---------------------------------------------------------------- errors

/** Same shape the real server will use: an HTTP status and a stable code the screens translate. */
export const ERROR_CODES = [
  'ENROLLMENT_REQUIRED', 'ORGANIZATION_REQUIRED', 'MODULE_LOCKED', 'PLAN_LIMIT', 'ORG_SUSPENDED', 'ORG_NOT_ACTIVE', 'FORBIDDEN', 'NOT_FOUND',
  'EMAIL_UNVERIFIED', 'DOMAIN_DNS_PENDING', 'SERVICE_UNAVAILABLE', 'LAST_ADMIN', 'PLAN_CHANGE_BLOCKED', 'APPOINTMENT_LIMIT', 'QUEUE_CLOSED', 'QUEUE_LINKED_SERVICE', 'COUNTER_OCCUPIED', 'COUNTER_UNAVAILABLE', 'SLOT_UNAVAILABLE', 'CHECK_IN_WINDOW', 'CHECK_IN_REFUSED', 'INVALID_CHECK_IN_CODE',
  'SLOT_TAKEN', 'INVALID', 'READ_ONLY', 'TRANSITION_REFUSED',
  // sent by the real backend
  'UNAUTHENTICATED', 'NO_ORGANIZATION', 'PLATFORM_UNAVAILABLE', 'EMAIL_TAKEN', 'WEAK_PASSWORD', 'EMAIL_NOT_VERIFIED',
  'NOT_PENDING_PAYMENT', 'INVALID_TOKEN', 'QUEUE_HAS_TICKETS', 'CONFLICT', 'INVALID_TRANSITION',
  'NOTHING_TO_PAY', 'PRICE_NOT_SET', 'PAYMENT_PROVIDER_UNAVAILABLE', 'UNAVAILABLE', 'INVALID_INPUT', 'IDENTITY_UNAVAILABLE', 'INVITATION_OTHER_ACCOUNT',
] as const;
export type ErrorCode = (typeof ERROR_CODES)[number];

export class ApiError extends Error {
  constructor(public status: number, public code: ErrorCode) { super(code); }
}

// ---------------------------------------------------------------- the api

export type { Invitation, OutboxMessage } from './api-server';

/**
 * The in-memory PROTOTYPE store, complete. Used by the public customer pages (not connected yet)
 * and by the tests of its business rules.
 */
export const prototypeStore = {
  subscribe: memory.subscribe,
  plans: () => memory.call(memory.plans),
  session: () => memory.call(memory.session),
  sites: () => memory.call(memory.sites),
  counter: (queueId: string) => memory.call(() => memory.counter(queueId)),
  callNext: (queueId: string) => memory.call(() => memory.callNext(queueId)),
  staff: () => memory.call(memory.staff),
  changePlan: (plan: PlanCode) => memory.call(() => memory.changePlan(plan)),
  downgradeChoice: () => memory.call(memory.downgradeChoice),
  confirmChoice: (siteIds: string[], staffIds: string[]) => memory.call(() => memory.confirmChoice(siteIds, staffIds)),
  payNow: () => memory.call(memory.payNow),
  publicQueue: (code: string) => memory.call(() => memory.publicQueue(code)),
  takeTicket: (code: string, name: string) => memory.call(() => memory.takeTicket(code, name)),
  organizations: () => memory.call(memory.organizations),
  platformAudit: () => memory.call(memory.platformAudit),
  platformSuspend: (orgId: string) => memory.call(() => memory.platformSuspend(orgId)),
  platformLift: (orgId: string) => memory.call(() => memory.platformLift(orgId)),
  platformCancel: (orgId: string) => memory.call(() => memory.platformCancel(orgId)),
  prototype: {
    scenario: () => memory.call(memory.scenario),
    setScenario: (patch: Partial<Scenario>) => memory.call(() => memory.setScenario(patch)),
    reset: () => memory.call(memory.reset),
    simulateCall: (ticketId: string) => memory.call(() => memory.simulateCall(ticketId)),
    runDailyJob: (when: 'today' | 'dueDate' | 'dueDatePlus3') => memory.call(() => memory.runDailyJob(when)),
  },
};

export const api = {
  /** The data hooks listen here and reload when data changed (a write to the server, or the prototype store). */
  subscribe: (listener: () => void) => {
    const fromServer = onServerChange(listener);
    const fromMemory = memory.subscribe(listener);
    return () => { fromServer(); fromMemory(); };
  },

  plans: server.plans,

  // organization space (staff) - real backend
  session: server.session,
  dashboard: server.dashboard,
  organizationServices: server.organizationServices,
  ensureServiceQueue: server.ensureServiceQueue,
  saveOrganizationService: server.saveOrganizationService,
  deactivateOrganizationService: server.deactivateOrganizationService,
  organizationCounters: server.organizationCounters,
  counterStations: server.counterStations,
  agentDesk: server.agentDesk,
  assistedArrival: server.assistedArrival,
  saveResourceHours: server.saveResourceHours,
  assistedAppointmentArrival: server.assistedAppointmentArrival,
  startDeskTicket: server.startDeskTicket,
  finishDeskTicket: server.finishDeskTicket,
  markDeskNoShow: server.markDeskNoShow,
  saveCounterLinks: server.saveCounterLinks,
  occupiedCounters: server.occupiedCounters,
  counterPresence: server.counterPresence,
  saveOrganizationCounter: server.saveOrganizationCounter,
  deactivateOrganizationCounter: server.deactivateOrganizationCounter,
  organizationAgents: server.organizationAgents,
  assignOrganizationAgent: server.assignOrganizationAgent,
  workspace: server.workspace,
  saveWorkspace: server.saveWorkspace,
  sites: server.sites,
  createSite: server.createSite,
  siteHours: server.siteHours,
  saveSiteHours: server.saveSiteHours,
  updateSite: server.updateSite,
  queues: server.queues,
  createQueue: server.createQueue,
  updateQueue: server.updateQueue,
  deleteQueue: server.deleteQueue,
  counter: server.counter,
  setQueueOpen: server.setQueueOpen,
  callNext: server.callNext,
  startService: server.startService,
  served: server.served,
  noShow: server.noShow,
  siteAppointments: server.siteAppointments,
  completeAppointment: server.completeAppointment,
  noShowAppointment: server.noShowAppointment,
  exportAppointments: server.exportAppointments,
  staff: server.staff,
  inviteStaff: server.inviteStaff,
  setStaffActive: server.setStaffActive,
  changeStaffRole: server.changeStaffRole,
  removeStaff: server.removeStaff,

  // plan modules: the server refuses them (403 MODULE_LOCKED) when the plan lacks them
  transferTicket: server.transferTicket,
  exportTickets: server.exportTickets,
  stats: server.stats,
  fullStats: server.fullStats,
  audit: server.audit,
  // every plan, the ORG_ADMIN: everything the organization has, before it leaves
  fullExport: server.fullExport,
  supportGrants: server.supportGrants,
  grantSupport: server.grantSupport,
  revokeSupport: server.revokeSupport,

  // billing (ORG_ADMIN) - real backend
  billing: server.billing,
  previewPlanChange: server.previewPlanChange,
  changePlan: server.changePlan,
  setCancellation: server.setCancellation,
  downgradeChoice: server.downgradeChoice,
  confirmChoice: server.confirmChoice,
  payNow: server.payNow,

  citizenMe: server.citizenMe,
  citizenBookings: server.citizenBookings,
  bookAsCitizen: server.bookAsCitizen,
  citizenBookingSlots: server.citizenBookingSlots,
  rescheduleCitizenBooking: server.rescheduleCitizenBooking,
  cancelCitizenBooking: server.cancelCitizenBooking,
  checkInCitizenBooking: server.checkInCitizenBooking,
  liveSlots: server.liveSlots,
  bookLive: server.bookLive,
  findLiveAppointment: server.findLiveAppointment,
  cancelLiveAppointment: server.cancelLiveAppointment,
  checkIn: server.checkIn,
  checkInCode: server.checkInCode,
  organizationArrivalCode: server.organizationArrivalCode,
  publicWorkspace: server.publicWorkspace,
  workspaceAddress: server.workspaceAddress,
  saveWorkspaceAddress: server.saveWorkspaceAddress,
  tenantAtHost: server.tenantAtHost,
  citizenTickets: server.citizenTickets,
  takeCitizenTicket: server.takeCitizenTicket,
  tenantDomain: server.tenantDomain,
  saveTenantDomain: server.saveTenantDomain,
  verifyTenantDomain: server.verifyTenantDomain,
  removeTenantDomain: server.removeTenantDomain,
  myAccess: server.myAccess,
  acceptInvite: server.acceptInvite,
  sendStaffInvite: server.sendStaffInvite,
  publicWorkspaceQueues: server.publicWorkspaceQueues,
  liveQueue: server.liveQueue,
  takeLiveTicket: server.takeLiveTicket,
  liveTicket: server.liveTicket,
  cancelLiveTicket: server.cancelLiveTicket,
  confirmDeparture: server.confirmDeparture,

  // public customer pages: reached by QR code or link, no account - PROTOTYPE store (step 2B)
  publicQueue: (code: string) => memory.call(() => memory.publicQueue(code)),
  takeTicket: (code: string, name: string) => memory.call(() => memory.takeTicket(code, name)),
  ticket: (id: string) => memory.call(() => memory.ticket(id)),
  cancelTicket: (id: string) => memory.call(() => memory.cancelTicket(id)),
  bookAppointment: (code: string, input: BookingInput) => memory.call(() => memory.bookAppointment(code, input)),
  appointmentByToken: (token: string) => memory.call(() => memory.appointmentByToken(token)),
  cancelAppointmentByToken: (token: string) => memory.call(() => memory.cancelAppointmentByToken(token)),

  // signup - real backend (e-mail and payment are simulated on the server)
  signup: server.signupDraft,
  signupChoose: server.signupChoose,
  signupAccount: server.signupAccount,
  signupEmails: server.signupEmails,
  signupVerify: server.signupVerify,
  checkout: server.checkout,
  pay: server.pay,
  completeFakePayment: server.completeFakePayment,
  onboarding: server.onboarding,
  workspaceProgress: server.workspaceProgress,

  // platform console (SUPER_ADMIN, SUPPORT) - real backend; no customer data in any answer
  platformMe: server.platformMe,
  organizations: server.organizations,
  platformAudit: server.platformAudit,
  platformSuspend: server.platformSuspend,
  platformLift: server.platformLift,
  paymentsToReview: server.paymentsToReview,
  resolvePaymentReview: server.resolvePaymentReview,

  // PROTOTYPE only: the scenario switcher of the customer pages (still on the prototype store).
  prototype: prototypeStore.prototype,
};

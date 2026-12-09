/**
 * The real backend, through the api-gateway. Only ./api.ts imports this file; screens never do.
 * It turns the server's answers into the types of ./api.ts, so the screens do not change.
 *
 *   /api/platform/**      platform-service: plans, signup, me, sites, staff, billing, audit, support access
 *   /api/platform/admin/**               platform-service: the provider's console
 *   /api/queues, /api/tickets, /api/stats queue-service (staff side)
 *   /api/appointments                    appointment-service (staff side)
 */
import {
  ApiError, type AuditEntry, type AuditQuery, type BillingOverview, type DowngradeChoice, type FullStats, type PaymentToReview,
  type PlanChange, type PlatformAuditEntry, type PlatformOrg, type Role, type SimpleStats, type SupportGrant,
  type Appointment, type Checkout, type Counter, type Dashboard, type OnboardingInput, type OrgStatus, type OrgType,
  type Plan, type PlanCode, type Queue, type QueueInput, type Session, type SignupDraft, type Site, type SiteInput,
  type StaffInput, type StaffMember, type Ticket, type WorkspaceSettings,
  type ServiceDefinition, type CounterDefinition, type CounterStation, type CounterLinks, type OccupiedCounter, type AgentDesk, type AgentAssignments, type WorkspaceAgent,
} from './api';
import { http, serverChanged } from './http';
import { dayOf, today as todayInCasablanca } from './clock';

// ---------------------------------------------------------------- what the server sends

type ServerPlan = Omit<Plan, 'monthlyPrice'> & { monthlyPrice: number | null };
type ServerMe = { user: Session['user']; org: Session['org'] | null; plan: ServerPlan | null; billing: Session['billing'] | null };
type ServerQueue = { id: number; siteId: string; name: string; prefix: string; counter: string; avgServiceMinutes: number; waiting: number; estimatedWaitMinutes: number; open: boolean; publicCode: string };
type ServerTicket = { id: string; code: string; status: Ticket['status']; queueId: number; queueName: string; counter: string; customerName: string | null; position: number; estimatedWaitMinutes: number; createdAt: string; calledAt: string | null };
type ServerCounter = { queue: ServerQueue; current: ServerTicket | null; waiting: ServerTicket[] };
type ServerAppointment = { id: string; siteId: string; queueId: number; startsAt: string; reason: string; status: Appointment['status']; createdAt: string; customerName: string | null };
type ServerSignupStatus = {
  organizationId: string; organizationName: string; type: OrgType; plan: PlanCode; status: OrgStatus; email: string; emailVerified: boolean;
  checkout: { plan: PlanCode; monthlyPriceMinor: number | null; periodStart: string; periodEnd: string; days: number; daysInMonth: number; nextFullPayment: string };
};
export type Invitation = { member: StaffMember; temporaryPassword: string };
export type OutboxMessage = { recipient: string; subject: string; body: string };

/** Prices are stored in centimes (minor units); the screens show dirhams. */
const dirhams = (minor: number | null) => (minor === null ? null : minor / 100);
const plan = (p: ServerPlan): Plan => ({ ...p, monthlyPrice: dirhams(p.monthlyPrice) });

// ---------------------------------------------------------------- reference

export const plans = async () => (await http<ServerPlan[]>('GET', '/api/platform/plans', undefined, { auth: false })).map(plan);

// ---------------------------------------------------------------- public queue and ticket

export type LiveAppointment = {
  id: string;
  startsAt: string;
  status: Appointment['status'];
  ticketId: string | null;
  serviceName: string | null;
};
export type LiveSlots = { queueName: string; available: string[]; color?: string };

export type LiveQueue = Pick<Queue, 'open' | 'waiting'> & {
  estimatedWaitMinutes: number | null;
  code: string; available: boolean; queueName: string; appointmentEnabled?: boolean; arrivalRequired?: boolean; color?: string;
};
export type LiveTicket = Pick<Ticket, 'id' | 'code' | 'status' | 'queueName' | 'counter' | 'position' |
  'createdAt' | 'calledAt' | 'readOnly'> & { estimatedWaitMinutes: number | null; departedAt: string | null; callExpiresAt?: string | null; estimatedAt?: string | null };

const publicRequest = { auth: false };
export type TenantDomain = { host: string | null; state: string; dnsName: string | null; dnsValue: string | null };
export const tenantDomain = () => http<TenantDomain>('GET','/api/platform/workspace/domain');
export const saveTenantDomain = (host: string) => http<TenantDomain>('PUT','/api/platform/workspace/domain',{host});
export const verifyTenantDomain = () => http<TenantDomain>('POST','/api/platform/workspace/domain/verify');
export const removeTenantDomain = () => http<void>('DELETE','/api/platform/workspace/domain');
export const tenantAtHost = () => http<{ tenantId: string; slug: string }>('GET', '/api/public/tenant', undefined, publicRequest);
export const myAccess = () => http<{ organizationId: string; name: string; role: string }[]>('GET', '/api/platform/access');
export const acceptInvite = (token: string) => http<{ organizationId: string; role: string }>('POST', '/api/platform/invitations/accept', { token });
export const sendStaffInvite = (input: StaffInput) => http<void>('POST', '/api/platform/workspace/invitations', input);
export type WorkspaceAddress = { handle: string; url: string | null };
export const workspaceAddress = () => http<WorkspaceAddress>('GET', '/api/platform/workspace/address');
export const saveWorkspaceAddress = (handle: string) => http<WorkspaceAddress>('PUT', '/api/platform/workspace/address', { handle });
export const publicWorkspace = (slug: string) =>
  http<Omit<WorkspaceSettings, 'tenantSlug'>>('GET', '/api/public/organizations/' + encodeURIComponent(slug), undefined, publicRequest);
export const publicWorkspaceQueues = (slug: string) =>
  http<{ code: string; name: string; open: boolean; appointmentEnabled?: boolean }[]>('GET',
    '/api/public/organizations/' + encodeURIComponent(slug) + '/queues', undefined, publicRequest);
const bookingsPath = '/api/public/appointments';
const citizenAppointments = '/api/citizen/appointments';
export const citizenMe = () => http<{ email: string }>('GET', '/api/citizen/me');
export const citizenBookings = () => http<LiveAppointment[]>('GET', citizenAppointments);
export const bookAsCitizen = (code: string, input: { startsAt: string; name: string; email: string; reason: string }) =>
  http<LiveAppointment>('POST', citizenAppointments + '/queues/' + encodeURIComponent(code), input);
export const citizenBookingSlots = (id: string, day: string) => http<LiveSlots>('GET', citizenAppointments + '/' + encodeURIComponent(id) + '/slots?day=' + encodeURIComponent(day));
export const rescheduleCitizenBooking = (id: string, startsAt: string) => http<LiveAppointment>('POST', citizenAppointments + '/' + encodeURIComponent(id) + '/reschedule', { startsAt });
export const cancelCitizenBooking = (id: string) =>
  http<LiveAppointment>('POST', citizenAppointments + '/' + encodeURIComponent(id) + '/cancel');
export const checkInCitizenBooking = (id: string, proof: string) =>
  http<LiveAppointment>('POST', citizenAppointments + '/' + encodeURIComponent(id) + '/check-in', { proof });
export const liveSlots = (code: string, day: string) =>
  http<LiveSlots>('GET', bookingsPath + '/queues/' + encodeURIComponent(code) + '/slots?day=' + encodeURIComponent(day), undefined, publicRequest);
export const bookLive = (code: string, input: { startsAt: string; name: string; email: string; reason: string }) =>
  http<{ token: string; appointment: LiveAppointment }>('POST', bookingsPath + '/queues/' + encodeURIComponent(code), input, publicRequest);
export const findLiveAppointment = (token: string) =>
  http<LiveAppointment>('GET', bookingsPath + '/' + encodeURIComponent(token), undefined, publicRequest);
export const cancelLiveAppointment = (token: string) =>
  http<LiveAppointment>('POST', bookingsPath + '/' + encodeURIComponent(token) + '/cancel', undefined, publicRequest);
export const checkIn = (token: string, proof: string) =>
  http<LiveAppointment>('POST', bookingsPath + '/' + encodeURIComponent(token) + '/check-in', { proof }, publicRequest);
export const organizationArrivalCode = () =>
  http<{ proof: string; lifetimeSeconds: number; tenantSlug: string; address?: string | null }>('GET', '/api/platform/workspace/arrival-code');
export const checkInCode = (queueId: string) =>
  http<{ proof: string }>('GET', '/api/queues/' + encodeURIComponent(queueId) + '/check-in-code');
export const liveQueue = (code: string) =>
  http<LiveQueue>('GET', `/api/public/queues/${encodeURIComponent(code)}`, undefined, publicRequest);
export const citizenTickets = () => http<{id:string;code:string;status:string;createdAt:string}[]>('GET','/api/citizen/tickets');
export const takeCitizenTicket = (code:string,name:string,proof:string|undefined,requestId:string) =>
  http<LiveTicket>('POST','/api/citizen/tickets/'+encodeURIComponent(code),{name,proof,requestId});
export const takeLiveTicket = (code: string, name: string, email: string, proof?: string, requestId?: string) =>
  http<LiveTicket>('POST', `/api/public/queues/${encodeURIComponent(code)}/tickets`, { name, email, proof, requestId }, publicRequest);
export const liveTicket = (id: string) =>
  http<LiveTicket>('GET', `/api/public/tickets/${encodeURIComponent(id)}`, undefined, publicRequest);
export const cancelLiveTicket = (id: string) =>
  http<LiveTicket>('POST', `/api/public/tickets/${encodeURIComponent(id)}/cancel`, undefined, publicRequest);
export const confirmDeparture = (id: string) =>
  http<LiveTicket>('POST', `/api/public/tickets/${encodeURIComponent(id)}/departure`, undefined, publicRequest);

// ---------------------------------------------------------------- organization space

export async function session(): Promise<Session> {
  const me = await http<ServerMe>('GET', '/api/platform/me');
  if (!me.org || !me.plan) throw new ApiError(403, 'NO_ORGANIZATION');
  return { user: me.user, org: me.org, plan: plan(me.plan), billing: me.billing ?? { notice: 'NONE', dueDate: null, suspendOn: null } };
}

const resourcesPath = '/api/platform/workspace';
export const ensureServiceQueue = (id: string) => http<ServiceDefinition>('POST', resourcesPath + '/services/' + encodeURIComponent(id) + '/queue');
export const organizationServices = () => http<ServiceDefinition[]>('GET', resourcesPath + '/services');
export const saveOrganizationService = (id: string | null, data: Omit<ServiceDefinition, 'id'>) =>
  http<ServiceDefinition>(id ? 'PUT' : 'POST', resourcesPath + '/services' + (id ? '/' + id : ''), data);
export const deactivateOrganizationService = (id: string) => http<void>('DELETE', resourcesPath + '/services/' + id);
export const saveCounterLinks = (changes: CounterLinks[]) => http<void>('PUT', resourcesPath + '/counter-links', { changes });
export const counterStations = () => http<CounterStation[]>('GET', resourcesPath + '/counter-stations');
export const organizationCounters = () => http<CounterDefinition[]>('GET', resourcesPath + '/counters');
export const saveOrganizationCounter = (id: string | null, data: Omit<CounterDefinition, 'id'>) =>
  http<CounterDefinition>(id ? 'PUT' : 'POST', resourcesPath + '/counters' + (id ? '/' + id : ''), data);
export const deactivateOrganizationCounter = (id: string) => http<void>('DELETE', resourcesPath + '/counters/' + id);
export const organizationAgents = () => http<WorkspaceAgent[]>('GET', resourcesPath + '/agents');
export const assignOrganizationAgent = (id: string, data: AgentAssignments) =>
  http<WorkspaceAgent>('PUT', resourcesPath + '/agents/' + id + '/assignments', data);
export const workspace = () => http<WorkspaceSettings>('GET', '/api/platform/workspace');
export const saveWorkspace = (input: Omit<WorkspaceSettings, "tenantSlug">) => http<WorkspaceSettings>('PUT', '/api/platform/workspace', input);
export const sites = () => http<Site[]>('GET', '/api/platform/sites');
export type WeeklyHours = { dayOfWeek: number; opensAt: string; closesAt: string };
export const siteHours = (siteId: string) => http<WeeklyHours[]>('GET', '/api/site-hours/' + encodeURIComponent(siteId));
export const saveSiteHours = (siteId: string, intervals: WeeklyHours[]) =>
  http<WeeklyHours[]>('PUT', '/api/site-hours/' + encodeURIComponent(siteId), { intervals });
export const createSite = (input: SiteInput) => http<Site>('POST', '/api/platform/sites', input);
export const updateSite = (id: string, input: SiteInput) => http<Site>('PUT', `/api/platform/sites/${encodeURIComponent(id)}`, input);

const queue = (q: ServerQueue): Queue => ({ ...q, id: String(q.id) });

export const queues = async (siteId: string) =>
  (await http<ServerQueue[]>('GET', `/api/queues?siteId=${encodeURIComponent(siteId)}`)).map(queue);
export const createQueue = async (siteId: string, input: QueueInput) =>
  queue(await http<ServerQueue>('POST', '/api/queues', { siteId, ...input, prefix: input.prefix.toUpperCase() }));
export const updateQueue = async (id: string, input: QueueInput) =>
  queue(await http<ServerQueue>('PUT', `/api/queues/${encodeURIComponent(id)}`, { ...input, prefix: input.prefix.toUpperCase() }));
export const deleteQueue = (id: string) => http<void>('DELETE', `/api/queues/${encodeURIComponent(id)}`);

async function counterView(view: ServerCounter): Promise<Counter> {
  const [all, siteList, me] = await Promise.all([queues(view.queue.siteId), sites(), session()]);
  const site = siteList.find(s => s.id === view.queue.siteId);
  const ticket = (t: ServerTicket): Ticket => ({
    ...t, queueId: String(t.queueId), customerName: t.customerName ?? '',
    siteId: view.queue.siteId, siteName: site?.name ?? '', shortName: site?.shortName ?? '', color: site?.color ?? '', tint: site?.tint ?? '',
    orgType: me.org.type, readOnly: false,
  });
  return {
    queue: queue(view.queue),
    current: view.current ? ticket(view.current) : null,
    waiting: view.waiting.map(ticket),
    otherQueues: all.filter(q => q.id !== String(view.queue.id)),
    readOnly: false,
  };
}

export const startDeskTicket = (id: string) => http<unknown>('POST', '/api/tickets/' + encodeURIComponent(id) + '/start');
export const finishDeskTicket = (id: string) => http<unknown>('POST', '/api/tickets/' + encodeURIComponent(id) + '/served');
export const markDeskNoShow = (id: string) => http<unknown>('POST', '/api/tickets/' + encodeURIComponent(id) + '/no-show');

export const assistedAppointmentArrival = (id: string) => http<LiveAppointment>('POST', '/api/appointments/' + encodeURIComponent(id) + '/assisted-arrival');

export const saveResourceHours = (kind: 'counters' | 'services', id: string, opensAt: string | null, closesAt: string | null) =>
  http<void>('PUT', '/api/platform/workspace/resource-hours/' + kind + '/' + encodeURIComponent(id), { opensAt, closesAt });

export const assistedArrival = (queueCode: string, name: string, requestId: string) =>
  http<LiveTicket>('POST', '/api/queues/assisted-arrivals', { queueCode, name, requestId });

export const agentDesk = async (counterId?: string, paused?: boolean, release = false): Promise<AgentDesk> => {
  const desk = await http<Omit<AgentDesk, 'queues'> & { queues: ServerQueue[] }>('POST', '/api/queues/agent-desk', { counterId, paused, release }, { notify: false });
  return { ...desk, queues: desk.queues.map(queue) };
};

export const counterPresence = () => http<{ counterId: string; paused: boolean }[]>('GET', '/api/queues/counter-presence');

export const occupiedCounters = () => http<OccupiedCounter[]>('GET', '/api/queues/occupied-counters');

const stationQuery = (counterId?: string) => counterId ? '?counterId=' + encodeURIComponent(counterId) : '';

export const counter = async (queueId: string, counterId?: string) => counterView(await http<ServerCounter>('GET', `/api/queues/${encodeURIComponent(queueId)}/counter${stationQuery(counterId)}`));
export const setQueueOpen = async (queueId: string, open: boolean) => counterView(await http<ServerCounter>('PUT', `/api/queues/${encodeURIComponent(queueId)}/status`, { open }));
export const callNext = async (queueId: string, counterId?: string) => counterView(await http<ServerCounter>('POST', `/api/queues/${encodeURIComponent(queueId)}/call-next${stationQuery(counterId)}`));
export const startService = async (ticketId: string) => counterView(await http<ServerCounter>('POST', '/api/tickets/' + encodeURIComponent(ticketId) + '/start'));
export const served = async (ticketId: string) => counterView(await http<ServerCounter>('POST', `/api/tickets/${encodeURIComponent(ticketId)}/served`));
export const noShow = async (ticketId: string) => counterView(await http<ServerCounter>('POST', `/api/tickets/${encodeURIComponent(ticketId)}/no-show`));

export async function siteAppointments(siteId: string): Promise<Appointment[]> {
  const [list, queueList, me, siteList] = await Promise.all([
    http<ServerAppointment[]>('GET', `/api/appointments?siteId=${encodeURIComponent(siteId)}`), queues(siteId), session(), sites(),
  ]);
  const siteName = siteList.find(s => s.id === siteId)?.name ?? '';
  return list.map(a => ({
    id: a.id, siteId: a.siteId, siteName, queueId: String(a.queueId), queueName: queueList.find(q => q.id === String(a.queueId))?.name ?? '',
    // the customer's e-mail stays on the server (it is only used for the reminder)
    startsAt: a.startsAt, reason: a.reason, customerName: a.customerName ?? '', email: '', status: a.status, orgType: me.org.type, readOnly: false,
  }));
}

async function closeAppointment(id: string, action: 'complete' | 'no-show'): Promise<Appointment> {
  const a = await http<ServerAppointment>('POST', `/api/appointments/${encodeURIComponent(id)}/${action}`);
  return (await siteAppointments(a.siteId)).find(x => x.id === a.id)!;
}
export const completeAppointment = (id: string) => closeAppointment(id, 'complete');
export const noShowAppointment = (id: string) => closeAppointment(id, 'no-show');

/** CSV of the site's appointments, made by the server (EXPORT module: 403 MODULE_LOCKED without it). */
export const exportAppointments = (siteId: string) =>
  http<string>('GET', `/api/appointments/export?siteId=${encodeURIComponent(siteId)}`, undefined, { text: true });

/** CSV of the site's tickets over a period, made by the server (EXPORT module). */
export const exportTickets = (siteId: string | undefined, from: string, to: string) =>
  http<string>('GET', `/api/tickets/export?${siteId ? "siteId=" + encodeURIComponent(siteId) + "&" : ""}from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`, undefined, { text: true });

/** Moves the ticket to the end of another queue of the site (TICKET_TRANSFER module). The counter it left is answered. */
export const transferTicket = async (ticketId: string, toQueueId: string) =>
  counterView(await http<ServerCounter>('POST', `/api/tickets/${encodeURIComponent(ticketId)}/transfer`, { toQueueId: Number(toQueueId) }));

/** Simple statistics (every plan) and full statistics (FULL_STATS module), counted by queue-service. */
export const stats = (siteId?: string) => http<SimpleStats>('GET', siteId ? '/api/stats?siteId=' + encodeURIComponent(siteId) : '/api/stats');
export const fullStats = (siteId: string | undefined, from: string, to: string) =>
  http<FullStats>('GET', `/api/stats/full?${siteId ? "siteId=" + encodeURIComponent(siteId) + "&" : ""}from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`);

/** Waiting, served and open queues from queue-service, appointments from appointment-service. */
export async function dashboard(siteId: string): Promise<Dashboard> {
  const [queueList, appointments, today] = await Promise.all([queues(siteId), siteAppointments(siteId), stats(siteId)]);
  const day = todayInCasablanca();
  return {
    waiting: queueList.reduce((n, q) => n + q.waiting, 0),
    servedToday: today.servedToday,
    appointmentsToday: appointments.filter(a => a.status === 'BOOKED' && dayOf(a.startsAt) === day).length,
    openQueues: queueList.filter(q => q.open).length,
  };
}

export const staff = () => http<StaffMember[]>('GET', '/api/platform/staff');
export const inviteStaff = (input: StaffInput) => http<Invitation>('POST', '/api/platform/staff', input);
export const setStaffActive = (id: string, active: boolean) => http<StaffMember[]>('PUT', `/api/platform/staff/${encodeURIComponent(id)}/active`, { active });
/** MANAGER needs the MANAGER_ROLE module; the last active ORG_ADMIN cannot be changed (409 LAST_ADMIN). */
export const changeStaffRole = (id: string, role: Role, siteIds: string[]) =>
  http<StaffMember[]>('PUT', `/api/platform/staff/${encodeURIComponent(id)}/role`, { role, siteIds });
export const removeStaff = (id: string) => http<StaffMember[]>('DELETE', `/api/platform/staff/${encodeURIComponent(id)}`);

/** The organization's own audit log (ORG_ADMIN, AUDIT module: Multi-sites). */
export const audit = (query: AuditQuery = {}) => http<AuditEntry[]>('GET', `/api/platform/audit${queryString(query)}`);

function queryString(query: Record<string, string | undefined>) {
  const params = new URLSearchParams();
  Object.entries(query).forEach(([k, v]) => { if (v) params.set(k, v); });
  const text = params.toString();
  return text ? `?${text}` : '';
}

/**
 * Everything the organization has (every plan, ORG_ADMIN), from the three services, in one JSON
 * document: what an organization takes with it before it cancels.
 */
export async function fullExport(): Promise<string> {
  const [platform, queueData, appointments] = await Promise.all([
    http<unknown>('GET', '/api/platform/export/full'), http<unknown>('GET', '/api/export/full'), http<unknown>('GET', '/api/appointments/export/full'),
  ]);
  return JSON.stringify({ exportedAt: new Date().toISOString(), platform, queues: queueData, appointments }, null, 2);
}

/** Support access (ORG_ADMIN): 1 to 72 hours, 24 by default. */
export const supportGrants = () => http<SupportGrant[]>('GET', '/api/platform/support-access');
export const grantSupport = (hours: number) => http<SupportGrant[]>('POST', '/api/platform/support-access', { hours });
export const revokeSupport = (id: string) => http<SupportGrant[]>('POST', `/api/platform/support-access/${encodeURIComponent(id)}/revoke`);

// ---------------------------------------------------------------- the provider's console (SUPER_ADMIN, SUPPORT)

type ServerOrgSummary = {
  id: string; name: string; type: OrgType; plan: PlanCode; pendingPlan: PlanCode | null; status: OrgStatus; suspensionReason: 'UNPAID' | 'MANUAL' | null;
  dueDate: string | null; graceUntil: string | null; cancelAtPeriodEnd: boolean; createdAt: string; usage: { sites: number; activeStaff: number };
};
type ServerAuditEntry = { id: string; at: string; organizationId: string | null; organizationName: string | null; actor: string; code: string; detail: string };

/** Who is signed in, when it is not a member of an organization (the provider's staff). */
export async function platformMe(): Promise<{ name: string; role: Role }> {
  const me = await http<ServerMe>('GET', '/api/platform/me');
  return { name: me.user.name, role: me.user.role };
}

const platformOrg = (o: ServerOrgSummary): PlatformOrg => ({
  id: o.id, name: o.name, type: o.type, plan: o.plan, pendingPlan: o.pendingPlan, status: o.status, suspensionReason: o.suspensionReason,
  dueDate: o.dueDate, createdAt: o.createdAt, selectionRequired: false, sites: o.usage.sites, staff: o.usage.activeStaff,
});

export const organizations = async () => (await http<ServerOrgSummary[]>('GET', '/api/platform/admin/organizations')).map(platformOrg);
export const platformSuspend = async (orgId: string) => platformOrg(await http<ServerOrgSummary>('POST', `/api/platform/admin/organizations/${encodeURIComponent(orgId)}/suspend`));
export const platformLift = async (orgId: string) => platformOrg(await http<ServerOrgSummary>('POST', `/api/platform/admin/organizations/${encodeURIComponent(orgId)}/lift`));

/** The global audit log, filtered by the server (organization, actor, dates, action code). */
export const platformAudit = async (query: AuditQuery = {}): Promise<PlatformAuditEntry[]> =>
  (await http<ServerAuditEntry[]>('GET', `/api/platform/admin/audit${queryString(query)}`)).map(e => ({
    id: e.id, at: e.at, actor: e.actor, code: e.code as AuditEntry['code'], detail: e.detail, orgId: e.organizationId ?? '', orgName: e.organizationName ?? '',
  }));

export const paymentsToReview = () => http<PaymentToReview[]>('GET', '/api/platform/admin/payments-to-review');
export const resolvePaymentReview = (eventId: string) =>
  http<PaymentToReview[]>('POST', `/api/platform/admin/payments-to-review/${encodeURIComponent(eventId)}/resolve`);

// ---------------------------------------------------------------- signup

/**
 * The unfinished signup lives in this tab only (sessionStorage): the choices made before the
 * account exists, then the signup id and its secret token, which prove the browser's right to
 * follow the signup (verify, pay) before it can sign in.
 */
type Stored = { type: OrgType | null; plan: PlanCode | null; orgName: string; adminName: string; email: string; signupId: string | null; signupToken: string | null };
const KEY = 'tiko-signup';
const empty = (): Stored => ({ type: null, plan: null, orgName: '', adminName: '', email: '', signupId: null, signupToken: null });

function stored(): Stored {
  try {
    return { ...empty(), ...(JSON.parse(sessionStorage.getItem(KEY) ?? '{}') as Partial<Stored>) };
  } catch {
    return empty();
  }
}
function store(value: Stored) {
  try {
    sessionStorage.setItem(KEY, JSON.stringify(value));
  } catch { /* private mode: the signup cannot be resumed after a reload */ }
  serverChanged();
}

const signupHeaders = (s: Stored) => ({ 'X-Signup-Token': s.signupToken ?? '' });

async function signupStatus(s: Stored): Promise<ServerSignupStatus | null> {
  if (!s.signupId) return null;
  try {
    return await http<ServerSignupStatus>('GET', `/api/platform/signup/${encodeURIComponent(s.signupId)}`, undefined, { auth: false, headers: signupHeaders(s) });
  } catch (e) {
    // expired or unknown: start again
    if (e instanceof ApiError && e.status === 404) { store(empty()); return null; }
    throw e;
  }
}

export async function signupDraft(): Promise<SignupDraft> {
  const s = stored();
  const status = await signupStatus(stored());
  return {
    type: status?.type ?? s.type, plan: status?.plan ?? s.plan,
    orgName: status?.organizationName ?? s.orgName, adminName: s.adminName, email: status?.email ?? s.email,
    emailVerified: status?.emailVerified ?? false, orgId: status?.organizationId ?? null, status: status?.status ?? null,
    onboarded: false,
  };
}

export async function signupChoose(type: OrgType, planCode: PlanCode | null): Promise<SignupDraft> {
  const s = stored();
  // a new choice after an account was created starts a new signup
  store({ ...(s.signupId ? empty() : s), type, plan: planCode });
  return signupDraft();
}

export async function signupAccount(orgName: string, adminName: string, email: string, password: string): Promise<SignupDraft> {
  const s = stored();
  if (!s.type || !s.plan) throw new ApiError(400, 'INVALID');
  const created = await http<{ signupId: string; signupToken: string }>('POST', '/api/platform/signup',
    { organizationName: orgName, type: s.type, plan: s.plan, adminName, email, password }, { auth: false });
  store({ ...s, orgName, adminName, email, signupId: created.signupId, signupToken: created.signupToken });
  return signupDraft();
}

/** SIMULATED e-mail: the messages the platform "sent" for this signup (no e-mail leaves the server). */
export async function signupEmails(): Promise<OutboxMessage[]> {
  const s = stored();
  if (!s.signupId) return [];
  return http<OutboxMessage[]>('GET', `/api/platform/signup/${encodeURIComponent(s.signupId)}/emails`, undefined, { auth: false, headers: signupHeaders(s) });
}

export const signupVerify = async (token: string) => {
  await http<{ verified: boolean }>('POST', '/api/platform/signup/verify', { token }, { auth: false });
};

export async function checkout(): Promise<Checkout> {
  const status = await signupStatus(stored());
  if (!status) throw new ApiError(404, 'NOT_FOUND');
  const c = status.checkout;
  return { plan: c.plan, monthlyPrice: dirhams(c.monthlyPriceMinor), periodStart: c.periodStart, periodEnd: c.periodEnd, days: c.days, daysInMonth: c.daysInMonth, nextFullPayment: c.nextFullPayment };
}

/**
 * Opens the payment provider's checkout (Stripe TEST mode, or the fake provider's SIMULATED page)
 * and sends the browser there. The organization becomes ACTIVE only when the provider's signed
 * event reaches the platform, never because the browser comes back.
 */
export async function pay() {
  const s = stored();
  if (!s.signupId) throw new ApiError(404, 'NOT_FOUND');
  const { redirectUrl } = await http<{ redirectUrl: string }>('POST', `/api/platform/signup/${encodeURIComponent(s.signupId)}/checkout`, undefined,
    { auth: false, headers: signupHeaders(s) });
  window.location.assign(redirectUrl);
}

/** The fake provider's page: "pay" the session (the platform signs and processes the event). */
export const completeFakePayment = async (session: string) => {
  await http('POST', '/api/platform/payments/fake/complete', { session }, { auth: false });
};

type WorkspaceProgress = { step: number; error: string | null };
export const workspaceProgress = () => http<WorkspaceProgress>('GET', '/api/platform/workspace/onboarding');
const saveProgress = (step: number, error?: string) =>
  http<WorkspaceProgress>('PUT', '/api/platform/workspace/onboarding', { step, error });

/** Each completed operation is recorded so a fresh session can resume the wizard. */
export async function onboarding(input: OnboardingInput): Promise<{ invited: { email: string; temporaryPassword: string } | null }> {
  const progress = await workspaceProgress();
  if (progress.step === 3) return { invited: null };
  let step = progress.step + 1;
  try {
    const profile = await workspace();
    const site = await http<{ id: string }>('POST', '/api/onboarding/workspace');
    if (step === 1) {
      await saveWorkspace({ name: input.siteName, address: input.address, logoUrl: profile.logoUrl, color: profile.color,
        contactEmail: profile.contactEmail, contactPhone: profile.contactPhone, opensAt: profile.opensAt, closesAt: profile.closesAt });
      await saveProgress(step);
      step++;
    }
    if (step === 2) {
      const queueName = input.queueName || 'Accueil';
      const prefix = (input.prefix || 'A').toUpperCase();
      const services = await organizationServices();
      const existing = services.find(item => item.code === 'ACCUEIL');
      const service = existing ?? await saveOrganizationService(null, { code: 'ACCUEIL', name: queueName, prefix,
        description: '', durationMinutes: 15, active: true, appointmentEnabled: true, walkInEnabled: true, queueCode: null });
      if (!service.queueCode) await ensureServiceQueue(service.id);
      await saveProgress(step);
      step++;
    }
    const email = input.inviteEmail.trim().toLowerCase();
    let invited: { email: string; temporaryPassword: string } | null = null;
    if (email && !(await staff()).some(member => member.email.toLowerCase() === email)) {
      await sendStaffInvite({ name: email.split('@')[0], email, role: 'AGENT', siteIds: [site.id] });
    }
    await saveProgress(step);
    return { invited };
  } catch (failure) {
    await saveProgress(step, 'SETUP_FAILED').catch(() => undefined);
    throw failure;
  }
}

// ---------------------------------------------------------------- billing (ORG_ADMIN)

export const billing = () => http<BillingOverview>('GET', '/api/platform/billing');
export const previewPlanChange = (target: PlanCode) => http<PlanChange>('GET', `/api/platform/billing/plan-change?plan=${encodeURIComponent(target)}`);
export const changePlan = (target: PlanCode) => http<PlanChange>('POST', '/api/platform/billing/plan-change', { plan: target });
export const setCancellation = (cancel: boolean) => http<BillingOverview>('POST', '/api/platform/billing/cancellation', { cancel });
export const downgradeChoice = () => http<DowngradeChoice>('GET', '/api/platform/billing/downgrade-choice');
export const confirmChoice = (siteIds: string[], staffIds: string[]) => http<DowngradeChoice>('POST', '/api/platform/billing/downgrade-choice', { siteIds, staffIds });

/** Pays everything owed on the provider's page (Stripe TEST mode, or the fake provider's simulated page). */
export async function payNow() {
  const { redirectUrl } = await http<{ redirectUrl: string }>('POST', '/api/platform/billing/checkout');
  window.location.assign(redirectUrl);
}

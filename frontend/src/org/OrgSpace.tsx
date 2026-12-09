/**
 * The organization space (/app/:page): what an organization's staff see.
 * The menu comes from the role, the plan and the status. Those can only take rights away, and the
 * api layer refuses the same things again, so the menu is a convenience, not a protection.
 */
import { createContext, useContext, useEffect, type ReactNode } from 'react';
import { Link, useLocation } from 'wouter';
import { TriangleAlert, ArrowLeft, BarChart3, Settings, CalendarDays, ChevronRight, History, LayoutDashboard, List, Lock, LogOut, Ticket, Users, Zap, type LucideIcon } from 'lucide-react';
import { ApiError, api, type ModuleCode, type Plan, type Role, type Session, type Site, type WorkspaceSettings } from '../api';
import { login, logout } from '../auth';
import { VocabularyProvider, errorText, formatDay, formatToday, useT, type TKey } from '../i18n';
import { useApi } from '../shared/use-api';
import { Brand, LockedBadge, lowestPlanWith, planName } from '../shared/ui';
import { DashboardPage } from './Dashboard';
import { AgentStationPage } from './AgentStation';
import { AppointmentsPage } from './Appointments';
import { QueuesPage } from './Queues';
import { WorkspacePage } from './Workspace';
import { ArrivalScreen } from './ArrivalScreen';
import { OperationsPage } from './Operations';
import { OrganizationResourcesPage } from './OrganizationResources';
import { TeamPage } from './Team';
import { PlanPage } from './Plan';
import { AuditPage } from './Audit';
import { StatsPage } from './Stats';

import { workspaceTheme } from '../shared/workspace-theme';

export type Page = 'dashboard' | 'station' | 'appointments' | 'queues' | 'stats' | 'workspace' | 'operations' | 'arrival' | 'team' | 'plan' | 'audit';

type NavItem = { page: Page; icon: LucideIcon; roles: Role[]; module?: ModuleCode };
const STAFF: Role[] = ['AGENT', 'MANAGER', 'ORG_ADMIN'];
const NAV: NavItem[] = [
  { page: 'dashboard', icon: LayoutDashboard, roles: STAFF },
  { page: 'operations', icon: Ticket, roles: ['ORG_ADMIN', 'MANAGER'] },
  { page: 'station', icon: Ticket, roles: ['AGENT'] },
  { page: 'appointments', icon: CalendarDays, roles: STAFF },
  { page: 'queues', icon: List, roles: ['MANAGER', 'ORG_ADMIN'] },
  { page: 'stats', icon: BarChart3, roles: STAFF },
  { page: 'workspace', icon: Settings, roles: ['ORG_ADMIN'] },
  { page: 'arrival', icon: Ticket, roles: ['ORG_ADMIN'] },
  { page: 'team', icon: Users, roles: ['MANAGER', 'ORG_ADMIN'] },
  { page: 'plan', icon: Zap, roles: ['ORG_ADMIN'] },
  { page: 'audit', icon: History, roles: ['ORG_ADMIN'], module: 'AUDIT' },
];

type OrgContextValue = { session: Session; plans: Plan[]; sites: Site[]; site: Site | null; workspace: WorkspaceSettings | null };
const OrgContext = createContext<OrgContextValue | null>(null);
export function useOrg() {
  const value = useContext(OrgContext);
  if (!value) throw new Error('useOrg outside the organization space');
  return value;
}
export const hasModule = (session: Session, module: ModuleCode) => session.plan.modules.includes(module);

// ---------------------------------------------------------------- entry and status gates

export function OrgSpace({ page, tab }: { page: string; tab?: string }) {
  const session = useApi(() => api.session(), []);
  if (session.error) return <SessionProblem error={session.error} />;
  if (!session.data) return <Screen eyebrowKey="org.eyebrow" titleKey="common.loading" />;
  return <VocabularyProvider type={session.data.org.type}><Gate session={session.data} page={page} tab={tab} /></VocabularyProvider>;
}

/** Not signed in, no organization, or the backend cannot be reached. */
function SessionProblem({ error }: { error: unknown }) {
  const code = error instanceof ApiError ? error.code : null;
  if (code === 'UNAUTHENTICATED') {
    return <Screen eyebrowKey="org.eyebrow" titleKey="org.gate.signIn.title" textKey="org.gate.signIn.text" action={['org.gate.signIn.action', () => login(window.location.pathname + window.location.search)]} />;
  }
  if (code === 'NO_ORGANIZATION') {
    return <Screen eyebrowKey="org.eyebrow" titleKey="org.gate.noOrganization.title" textKey="org.gate.noOrganization.text" action={['org.signOut', logout]} />;
  }
  return <Screen eyebrowKey="org.eyebrow" titleKey="org.gate.unavailable.title" textKey="org.gate.unavailable.text" />;
}

function Gate({ session, page, tab }: { session: Session; page: string; tab?: string }) {
  const { org, user } = session;
  if (!STAFF.includes(user.role)) return <Screen eyebrowKey="org.eyebrow" titleKey="org.gate.platformRole.title" textKey="org.gate.platformRole.text" link={['/platform', 'org.gate.platformRole.link']} />;
  if (org.status === 'PENDING_PAYMENT') return <Screen eyebrowKey="org.eyebrow" titleKey="org.gate.pending.title" textKey="org.gate.pending.text" link={['/signup/payment', 'org.gate.pending.link']} />;
  if (org.status === 'CANCELLED') return <Screen eyebrowKey="org.eyebrow" titleKey="org.gate.cancelled.title" textKey="org.gate.cancelled.text" />;
  if (org.status === 'SUSPENDED' && user.role !== 'ORG_ADMIN') return <Screen eyebrowKey="org.eyebrow" titleKey="org.gate.suspended.title" textKey="org.gate.suspended.text" />;
  return <Loaded session={session} page={page} tab={tab} />;
}

function Loaded({ session, page, tab }: { session: Session; page: string; tab?: string }) {
  const suspended = session.org.status === 'SUSPENDED';
  const plans = useApi(() => api.plans(), []);
  // a suspended organization's admin only reaches the plan page: no site data is asked for
  const sites = useApi(() => (suspended ? Promise.resolve([] as Site[]) : api.sites()), [suspended, session.plan.code, session.user.role]);
  const workspace = useApi(() => suspended ? Promise.resolve(null) : api.workspace(), [suspended, session.org.id]);
  if (!plans.data || !sites.data) return <Screen eyebrowKey="org.eyebrow" titleKey="common.loading" />;
  const site = sites.data.find(s => !s.readOnly) ?? sites.data[0] ?? null;
  return (
    <OrgContext.Provider value={{ session, plans: plans.data, sites: sites.data, site, workspace: workspace.data ?? null }}>
      <Shell page={page} tab={tab} />
    </OrgContext.Provider>
  );
}

/** Full-page message used by the gates. */
export function Screen({ eyebrowKey, titleKey, textKey, link, action }: { eyebrowKey: TKey; titleKey: TKey; textKey?: TKey; link?: [string, TKey]; action?: [TKey, () => void] }) {
  const t = useT();
  return (
    <main className="decisions-page landing-bg" data-testid="access-screen">
      <header className="landing-nav pill-nav"><Brand /><Link href="/" className="btn-light"><ArrowLeft size={15} /> {t('common.home')}</Link></header>
      <section className="decisions-content" role="status">
        <div className="label">{t(eyebrowKey)}</div>
        <h1>{t(titleKey)}</h1>
        {textKey && <p className="muted">{t(textKey)}</p>}
        {link && <Link href={link[0]} className="btn-dark">{t(link[1])}</Link>}
        {action && <button className="btn-dark" onClick={action[1]} data-testid="screen-action">{t(action[0])}</button>}
      </section>
    </main>
  );
}

// ---------------------------------------------------------------- shell

function Shell({ page, tab }: { page: string; tab?: string }) {
  const t = useT();
  const [, navigate] = useLocation();
  const { session, plans, workspace } = useOrg();
  const name = workspace?.name ?? session.org.name;
  const role = session.user.role;
  // suspended, or a downgrade waiting for the admin's choice: the admin only reaches the plan page
  const restricted = session.org.status === 'SUSPENDED' || (session.org.selectionRequired && role === 'ORG_ADMIN');
  const items = NAV.filter(item => item.roles.includes(role));
  const usableItem = (item: NavItem) => (!restricted || item.page === 'plan') && (!item.module || hasModule(session, item.module));
  const alias = page === 'counter' ? (role === 'AGENT' ? 'station' : 'operations/supervision')
    : page === 'resources' && role === 'ORG_ADMIN' ? 'operations/counters'
      : page === 'sites' ? 'workspace' : null;
  const current = items.find(item => item.page === page && (!restricted || item.page === 'plan'));
  const fallback: Page = restricted ? 'plan' : role === 'AGENT' ? 'station' : 'operations';

  useEffect(() => {
    if (!current) navigate(`/app/${!restricted && alias ? alias + window.location.search + window.location.hash : fallback}`, { replace: true });
  }, [current, alias, restricted, fallback, navigate]);
  if (!current) return null;

  const title = t(`org.nav.${current.page}` as TKey);
  return (
    <div className="tenant-shell" {...workspaceTheme(workspace?.color)}>
      <aside className="dash-sidebar">
        <Brand href="/app/dashboard" />
        <div className="tenant-switch">
          {workspace?.logoUrl
            ? <img className="org-mark" src={workspace.logoUrl} alt="" referrerPolicy="no-referrer" />
            : <span className="org-mark">{name.slice(0, 2).toUpperCase()}</span>}
          <span><b>{name}</b></span>
        </div>
        <div className="sidebar-label">{t('org.eyebrow')}</div>
        <Link href="/access" className="text-link">Changer d’espace</Link>
        <nav className="tenant-links">
          {items.map(item => {
            const Icon = item.icon;
            const enabled = usableItem(item);
            const lockedPlan = item.module && !hasModule(session, item.module) ? lowestPlanWith(item.module, plans) : null;
            return (
              <button key={item.page} onClick={() => enabled && navigate(`/app/${item.page}`)} className={`${page === item.page ? 'active' : ''} ${enabled ? '' : 'nav-locked'}`} aria-disabled={!enabled} data-testid={`nav-${item.page}`}>
                <Icon size={17} />{t(`org.nav.${item.page}` as TKey)}
                {!enabled && (lockedPlan ? <span className="nav-lock-plan">{planName(t, lockedPlan)}</span> : <Lock size={13} className="nav-lock" />)}
              </button>
            );
          })}
        </nav>
        <div className="sidebar-bottom"><div className="agent-card"><span className="agent-avatar">{session.user.initials}</span><span><b>{session.user.name}</b><small>{t(`role.${role}` as TKey)}</small></span></div></div>
      </aside>
      <main className="tenant-main">
        <header className="tenant-topbar">
          <div className="crumb"><span>{name}</span><ChevronRight size={14} /><b>{title}</b></div>
          <div className="topbar-right"><span className="today-label">{formatToday()}</span><span className="tenant-profile">{session.user.initials}</span><button className="icon-button" onClick={logout} aria-label={t('org.signOut')} title={t('org.signOut')} data-testid="sign-out"><LogOut size={16} /></button></div>
        </header>
        <section className="tenant-content">
          <StatusBanner />
          <div className="page-heading"><div><div className="label">{t('org.eyebrow')} · {name.toUpperCase()}</div><h1>{title}</h1></div></div>
          <PageBody page={current.page} tab={tab} />
        </section>
      </main>
    </div>
  );
}

function StatusBanner() {
  return <><BillingBanner /><ReadOnlyBanner /></>;
}

function BillingBanner() {
  const t = useT();
  const { session } = useOrg();
  const { org, user } = session;
  // dates computed by the server (Africa/Casablanca), never by the browser
  const { notice, dueDate, suspendOn } = session.billing;
  if (notice === 'DUE_SOON' && dueDate) {
    return (
      <div className="status-banner amber" data-testid="banner-due-soon">
        <TriangleAlert size={18} />
        <span>{t('billing.banner.dueSoon', { due: formatDay(dueDate) })}</span>
        {user.role === 'ORG_ADMIN' && <Link href="/app/plan" className="text-link">{t('org.banner.pay')}</Link>}
      </div>
    );
  }
  if (org.status === 'PAST_DUE' || notice === 'PAST_DUE') {
    const due = dueDate ?? org.dueDate ?? '';
    return (
      <div className="status-banner amber" data-testid="banner-past-due">
        <TriangleAlert size={18} />
        <span>{t('org.banner.pastDue', { due: due ? formatDay(due) : '', suspendOn: suspendOn ? formatDay(suspendOn) : '—' })}</span>
        {user.role === 'ORG_ADMIN' && <Link href="/app/plan" className="text-link">{t('org.banner.pay')}</Link>}
      </div>
    );
  }
  if (org.status === 'SUSPENDED') {
    return <div className="status-banner red" data-testid="banner-suspended"><Lock size={18} /><span>{t(org.suspensionReason === 'MANUAL' ? 'org.banner.suspendedManual' : 'org.banner.suspendedUnpaid')}</span></div>;
  }
  return null;
}

/** After a downgrade over the limits: what is read-only, and who must choose. */
function ReadOnlyBanner() {
  const t = useT();
  const { session, site } = useOrg();
  const { org, user } = session;
  if (org.selectionRequired && user.role === 'ORG_ADMIN') {
    return <div className="status-banner amber" data-testid="banner-choose"><TriangleAlert size={18} /><span>{t('org.banner.chooseActive')}</span></div>;
  }
  if (user.readOnly) return <div className="status-banner amber" data-testid="banner-user-read-only"><Lock size={18} /><span>{t('org.banner.youReadOnly')}</span></div>;
  if (site?.readOnly) return <div className="status-banner amber" data-testid="banner-site-read-only"><Lock size={18} /><span>{t('org.banner.siteReadOnly')}</span></div>;
  return null;
}

function PageBody({ page, tab }: { page: Page; tab?: string }) {
  const t = useT();
  const { site, session } = useOrg();
  const needsSite: Page[] = ['dashboard', 'appointments', 'queues', 'stats'];
  if (needsSite.includes(page) && !site) return <div className="soft-card empty-panel"><h2>{t('org.noSite.title')}</h2><p className="muted">{t('org.noSite.text')}</p></div>;
  switch (page) {
    case 'dashboard': return <DashboardPage />;
    case 'station': return <AgentStationPage />;
    case 'appointments': return <AppointmentsPage />;
    case 'queues': return <QueuesPage />;
    case 'stats': return <StatsPage />;
    case 'workspace': return <WorkspacePage />;
    case 'operations': return <OperationsPage tab={tab} />;
    case 'arrival': return <ArrivalScreen />;
    case 'team': return <><TeamPage />{session.user.role === 'ORG_ADMIN' && <OrganizationResourcesPage section="agents" />}</>;
    case 'plan': return <PlanPage />;
    case 'audit': return <AuditPage />;
  }
}

/** Shown in place of a module the plan does not include. The api refuses it with 403 as well. */
export function LockedPanel({ module, error }: { module: ModuleCode; error?: unknown }) {
  const t = useT();
  const { plans } = useOrg();
  return (
    <div className="soft-card empty-panel" data-testid="locked-panel">
      <LockedBadge plan={lowestPlanWith(module, plans)} />
      <h2>{t(`module.${module}` as TKey)}</h2>
      <p className="muted">{t('module.lockedText')}</p>
      {error ? <p className="muted small-print">{t('module.serverSaid', { reason: errorText(t, error) })}</p> : null}
    </div>
  );
}

export function PageTools({ children }: { children: ReactNode }) {
  return <div className="filter-bar soft-card">{children}</div>;
}

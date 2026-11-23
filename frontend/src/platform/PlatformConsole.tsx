/**
 * Platform console (/platform/:page), on the real backend. SUPER_ADMIN sees every organization and
 * is the only one who can suspend by hand (reason MANUAL) or lift that suspension; SUPPORT sees the
 * same, read-only (the server refuses every write of SUPPORT). Every status change goes through the
 * platform's transition rules; refused ones land in the audit log.
 *
 * The provider's API answers organization-level data only (plan, status, usage, audit codes):
 * never a customer's name, e-mail, ticket or appointment.
 */
import { useState } from 'react';
import { useLocation } from 'wouter';
import { Building2, History, LifeBuoy, Lock, ShieldCheck } from 'lucide-react';
import { ApiError, api, type AuditQuery, type PlatformOrg } from '../api';
import { login, logout } from '../auth';
import { formatDate, formatDay, formatTime, formatToday, useT, type TKey } from '../i18n';
import { useApi } from '../shared/use-api';
import { Brand, ConfirmDialog, ErrorNote, Pill, StatTile, planName } from '../shared/ui';
import { Screen } from '../org/OrgSpace';
import { STATUS_TONE } from '../org/Plan';
import { AuditFilters } from '../org/Audit';
import { openAsSupport } from '../support';

type Page = 'organizations' | 'support' | 'audit';
const PAGES: { page: Page; icon: typeof Building2 }[] = [
  { page: 'organizations', icon: Building2 },
  { page: 'support', icon: LifeBuoy },
  { page: 'audit', icon: History },
];

export function PlatformConsole({ page }: { page: string }) {
  const t = useT();
  const [, navigate] = useLocation();
  const me = useApi(() => api.platformMe(), []);
  const current: Page = page === 'audit' || page === 'support' ? page : 'organizations';
  if (me.error instanceof ApiError && me.error.code === 'UNAUTHENTICATED') {
    return <Screen eyebrowKey="platform.eyebrow" titleKey="org.gate.signIn.title" textKey="org.gate.signIn.text" action={['org.gate.signIn.action', () => login(`/platform/${current}`)]} />;
  }
  if (me.error) return <Screen eyebrowKey="platform.eyebrow" titleKey="org.gate.unavailable.title" textKey="org.gate.unavailable.text" />;
  const role = me.data?.role;
  if (!role) return null;
  if (role !== 'SUPER_ADMIN' && role !== 'SUPPORT') {
    return <Screen eyebrowKey="platform.eyebrow" titleKey="platform.forbidden.title" textKey="platform.forbidden.text" action={['org.signOut', logout]} />;
  }
  const readOnly = role === 'SUPPORT';
  return (
    <div className="tenant-shell">
      <aside className="dash-sidebar">
        <Brand href="/platform" />
        <div className="sidebar-label">{t('platform.eyebrow')}</div>
        <nav className="tenant-links">
          {PAGES.map(({ page: p, icon: Icon }) => (
            <button key={p} className={current === p ? 'active' : ''} onClick={() => navigate(`/platform/${p}`)} data-testid={`platform-nav-${p}`}><Icon size={17} />{t(`platform.nav.${p}` as TKey)}</button>
          ))}
        </nav>
        <div className="sidebar-bottom"><div className="agent-card"><span className="agent-avatar">{readOnly ? 'SU' : 'SA'}</span><span><b>{me.data!.name}</b><small>{t(`role.${role}` as TKey)}</small></span></div></div>
      </aside>
      <main className="tenant-main">
        <header className="tenant-topbar">
          <div className="crumb"><span>{t('platform.eyebrow')}</span></div>
          <div className="topbar-right"><span className="today-label">{formatToday()}</span><button className="icon-button" onClick={logout} aria-label={t('org.signOut')} title={t('org.signOut')}><Lock size={16} /></button></div>
        </header>
        <section className="tenant-content">
          {readOnly && <div className="status-banner amber" data-testid="support-read-only"><Lock size={18} /><span>{t('platform.readOnly')}</span></div>}
          <div className="page-heading"><div><div className="label">{t('platform.eyebrow')}</div><h1>{t(`platform.nav.${current}` as TKey)}</h1></div></div>
          {current === 'organizations' ? <Organizations readOnly={readOnly} /> : current === 'support' ? <SupportAccess /> : <AuditLog />}
        </section>
      </main>
    </div>
  );
}

// ---------------------------------------------------------------- organizations

type Action = { kind: 'suspend' | 'lift'; org: PlatformOrg };

function Organizations({ readOnly }: { readOnly: boolean }) {
  const t = useT();
  const orgs = useApi(() => api.organizations(), []);
  const [action, setAction] = useState<Action | null>(null);
  const [error, setError] = useState<unknown>(null);
  const list = orgs.data ?? [];

  const run = () => {
    if (!action) return;
    const { kind, org } = action;
    setAction(null); setError(null);
    (kind === 'suspend' ? api.platformSuspend(org.id) : api.platformLift(org.id)).catch(setError);
  };

  if (orgs.error) return <ErrorNote error={orgs.error} />;
  return (
    <>
      <div className="stat-grid">
        {(['ACTIVE', 'PAST_DUE', 'SUSPENDED', 'PENDING_PAYMENT'] as const).map(status => (
          <StatTile key={status} title={t(`status.${status}` as TKey)} value={String(list.filter(o => o.status === status).length)} icon={<Building2 size={18} />} />
        ))}
      </div>
      <ErrorNote error={error} />
      <div className="table-card soft-card">
        <div className="table-caption"><span>{t('platform.nav.organizations')}</span><span>{t('platform.count', { n: list.length })}</span></div>
        <table>
          <thead><tr><th>{t('platform.org')}</th><th>{t('platform.plan')}</th><th>{t('platform.status')}</th><th>{t('platform.sites')}</th><th>{t('platform.staff')}</th><th>{t('platform.due')}</th>{!readOnly && <th />}</tr></thead>
          <tbody>
            {list.map(o => (
              <tr key={o.id} data-testid={`platform-org-${o.id}`}>
                <td>{o.name}<small className="cell-sub">{t(`orgType.${o.type}` as TKey)}</small></td>
                <td>{planName(t, o.plan)}{o.pendingPlan && <small className="cell-sub">→ {planName(t, o.pendingPlan)}</small>}</td>
                <td><Pill tone={STATUS_TONE[o.status]}>{t(`status.${o.status}` as TKey)}</Pill>{o.suspensionReason && <small className="cell-sub">{t(`suspension.${o.suspensionReason}` as TKey)}</small>}</td>
                <td>{o.sites}</td>
                <td>{o.staff}</td>
                <td>{o.dueDate ? formatDay(o.dueDate) : '—'}</td>
                {!readOnly && (
                  <td className="row-actions">
                    {/* stays available so a refused transition can be seen in the audit log */}
                    {o.status === 'SUSPENDED' && o.suspensionReason === 'MANUAL'
                      ? <button className="text-link" onClick={() => setAction({ kind: 'lift', org: o })}>{t('platform.lift')}</button>
                      : <button className="text-link" onClick={() => setAction({ kind: 'suspend', org: o })}>{t('platform.suspend')}</button>}
                  </td>
                )}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p className="muted small-print"><ShieldCheck size={13} /> {t('platform.rules')} {t('platform.staffNote')}</p>
      <PaymentsToReview readOnly={readOnly} />
      <FailedEmails readOnly={readOnly} />
      {action && (
        <ConfirmDialog
          title={t(`platform.${action.kind}.title` as TKey, { name: action.org.name })}
          message={t(`platform.${action.kind}.text` as TKey)}
          confirm={t(`platform.${action.kind}` as TKey)}
          onClose={() => setAction(null)}
          onConfirm={run}
        />
      )}
    </>
  );
}

/** E-mails that failed after the last retry: the template and the error, never the recipient or the content. */
function FailedEmails({ readOnly }: { readOnly: boolean }) {
  const t = useT();
  const items = useApi(() => api.failedEmails(), []);
  const [error, setError] = useState<unknown>(null);
  const list = items.data ?? [];
  return (
    <>
      <h2 className="sub-heading">{t('platform.emails.title')} <Pill tone={list.length ? 'red' : 'green'}>{list.length}</Pill></h2>
      <ErrorNote error={error ?? items.error} />
      <div className="table-card soft-card" data-testid="failed-emails">
        <table>
          <thead><tr><th>{t('platform.org')}</th><th>{t('platform.emails.template')}</th><th>{t('platform.emails.attempts')}</th><th>{t('platform.emails.error')}</th>{!readOnly && <th />}</tr></thead>
          <tbody>
            {list.length ? list.map(e => (
              <tr key={e.id}>
                <td>{e.organizationName}<small className="cell-sub">{formatDate(e.createdAt, 'short')} {formatTime(e.createdAt)}</small></td>
                <td>{e.template}</td>
                <td>{e.attempts}</td>
                <td>{e.lastError ?? '—'}</td>
                {!readOnly && <td><button className="text-link" onClick={() => { setError(null); api.resendEmail(e.id).catch(setError); }}>{t('platform.emails.resend')}</button></td>}
              </tr>
            )) : <tr><td colSpan={readOnly ? 4 : 5} className="muted">{t('platform.emails.empty')}</td></tr>}
          </tbody>
        </table>
      </div>
    </>
  );
}

/** Provider events ignored as stale (out of order): maybe a real payment, a human checks each one. */
function PaymentsToReview({ readOnly }: { readOnly: boolean }) {
  const t = useT();
  const items = useApi(() => api.paymentsToReview(), []);
  const [error, setError] = useState<unknown>(null);
  const list = items.data ?? [];
  return (
    <>
      <h2 className="sub-heading">{t('platform.review.title')} <Pill tone={list.length ? 'amber' : 'green'}>{list.length}</Pill></h2>
      <ErrorNote error={error ?? items.error} />
      <div className="table-card soft-card" data-testid="payments-to-review">
        <table>
          <thead><tr><th>{t('platform.org')}</th><th>{t('platform.review.event')}</th><th>{t('platform.review.received')}</th><th>{t('platform.review.payment')}</th>{!readOnly && <th />}</tr></thead>
          <tbody>
            {list.length ? list.map(r => (
              <tr key={r.eventId}>
                <td>{r.organizationName}</td>
                <td>{r.eventId}<small className="cell-sub">{formatDate(r.eventCreatedAt, 'short')} {formatTime(r.eventCreatedAt)}</small></td>
                <td className="table-time">{formatDate(r.receivedAt, 'short')} {formatTime(r.receivedAt)}</td>
                <td>{r.paymentStatus ?? '—'}{r.amountMinor !== null && <small className="cell-sub">{(r.amountMinor / 100).toFixed(2)} MAD</small>}</td>
                {!readOnly && <td><button className="text-link" onClick={() => { setError(null); api.resolvePaymentReview(r.eventId).catch(setError); }}>{t('platform.review.resolve')}</button></td>}
              </tr>
            )) : <tr><td colSpan={readOnly ? 4 : 5} className="muted">{t('platform.review.empty')}</td></tr>}
          </tbody>
        </table>
      </div>
    </>
  );
}

// ---------------------------------------------------------------- support access

/**
 * The organizations whose ORG_ADMIN granted support access, and until when. Opening one shows its
 * organization space read-only (role SUPPORT, decided by the server at each request); every request
 * is written to that organization's audit log. Without an active grant, nothing can be opened.
 */
function SupportAccess() {
  const t = useT();
  const orgs = useApi(() => api.organizations(), []);
  const granted = (orgs.data ?? []).filter(o => o.supportAccessUntil);
  const open = (o: PlatformOrg) => {
    openAsSupport({ id: o.id, name: o.name });
    window.location.assign('/app/dashboard');
  };
  if (orgs.error) return <ErrorNote error={orgs.error} />;
  return (
    <>
      <p className="muted">{t('support.consoleText')}</p>
      <div className="table-card soft-card" data-testid="support-grants">
        <table>
          <thead><tr><th>{t('platform.org')}</th><th>{t('platform.plan')}</th><th>{t('platform.status')}</th><th>{t('support.until')}</th><th /></tr></thead>
          <tbody>
            {granted.length ? granted.map(o => (
              <tr key={o.id}>
                <td>{o.name}<small className="cell-sub">{t(`orgType.${o.type}` as TKey)}</small></td>
                <td>{planName(t, o.plan)}</td>
                <td><Pill tone={STATUS_TONE[o.status]}>{t(`status.${o.status}` as TKey)}</Pill></td>
                <td className="table-time">{formatDate(o.supportAccessUntil!, 'short')} {formatTime(o.supportAccessUntil!)}</td>
                <td><button className="btn-teal" onClick={() => open(o)} data-testid={`open-support-${o.id}`}>{t('support.open')}</button></td>
              </tr>
            )) : <tr><td colSpan={5} className="muted">{orgs.data ? t('support.none') : t('common.loading')}</td></tr>}
          </tbody>
        </table>
      </div>
      <p className="muted small-print"><ShieldCheck size={13} /> {t('support.consoleNote')}</p>
    </>
  );
}

// ---------------------------------------------------------------- audit log (all organizations)

function AuditLog() {
  const t = useT();
  const orgs = useApi(() => api.organizations(), []);
  const [query, setQuery] = useState<AuditQuery>({});
  const entries = useApi(() => api.platformAudit(query), [query.organization, query.code, query.actor, query.from, query.to]);
  const rows = entries.data ?? [];
  return (
    <>
      <AuditFilters query={query} onChange={setQuery}>
        <select className="plain-select" value={query.organization ?? ''} onChange={e => setQuery({ ...query, organization: e.target.value || undefined })} aria-label={t('platform.org')} data-testid="audit-org">
          <option value="">{t('platform.audit.allOrgs')}</option>
          {(orgs.data ?? []).map(o => <option key={o.id} value={o.id}>{o.name}</option>)}
        </select>
      </AuditFilters>
      <ErrorNote error={entries.error} />
      <div className="table-card soft-card">
        <div className="table-caption"><span>{t('platform.nav.audit')}</span><span>{t('platform.audit.count', { n: rows.length })}</span></div>
        <table>
          <thead><tr><th>{t('org.audit.when')}</th><th>{t('platform.org')}</th><th>{t('org.audit.actor')}</th><th>{t('org.audit.action')}</th><th>{t('org.audit.detail')}</th></tr></thead>
          <tbody>
            {rows.length ? rows.map(a => (
              <tr key={a.id} className={a.code === 'TRANSITION_REFUSED' ? 'refused-row' : ''}>
                <td className="table-time">{formatDate(a.at, 'short')} {formatTime(a.at)}</td><td>{a.orgName || t('platform.audit.platform')}</td><td>{a.actor}</td><td>{t(`audit.${a.code}` as TKey)}</td><td>{a.detail}</td>
              </tr>
            )) : <tr><td colSpan={5} className="muted">{entries.data ? t('platform.audit.empty') : t('common.loading')}</td></tr>}
          </tbody>
        </table>
      </div>
      <p className="muted small-print">{t('platform.audit.note')}</p>
    </>
  );
}

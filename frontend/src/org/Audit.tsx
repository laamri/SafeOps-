import { useState } from 'react';
import { ApiError, AUDIT_CODES, api, type AuditQuery } from '../api';
import { formatDate, formatTime, useT, type TKey } from '../i18n';
import { useApi } from '../shared/use-api';
import { ErrorNote } from '../shared/ui';
import { LockedPanel, PageTools, hasModule, useOrg } from './OrgSpace';

/** Filters of an audit log: on the stable action code, never on the sentence shown. Sent to the server. */
export function AuditFilters({ query, onChange, children }: { query: AuditQuery; onChange: (q: AuditQuery) => void; children?: React.ReactNode }) {
  const t = useT();
  const set = (patch: AuditQuery) => onChange({ ...query, ...patch });
  return (
    <PageTools>
      {children}
      <select className="plain-select" value={query.code ?? ''} onChange={e => set({ code: e.target.value || undefined })} aria-label={t('org.audit.action')} data-testid="audit-code">
        <option value="">{t('org.audit.allActions')}</option>
        {[...AUDIT_CODES].sort().map(code => <option key={code} value={code}>{t(`audit.${code}` as TKey)}</option>)}
      </select>
      <input className="plain-input" placeholder={t('org.audit.actorPlaceholder')} value={query.actor ?? ''} onChange={e => set({ actor: e.target.value || undefined })} aria-label={t('org.audit.actor')} />
      <label className="filter-date">{t('org.stats.from')} <input type="date" value={query.from ?? ''} onChange={e => set({ from: e.target.value || undefined })} /></label>
      <label className="filter-date">{t('org.stats.to')} <input type="date" value={query.to ?? ''} onChange={e => set({ to: e.target.value || undefined })} /></label>
    </PageTools>
  );
}

/**
 * The organization's own audit log (ORG_ADMIN, Multi-sites). On another plan the menu shows it as
 * locked, and the server refuses it on its own (403 MODULE_LOCKED): its answer is shown.
 */
export function AuditPage() {
  const t = useT();
  const { session } = useOrg();
  const [query, setQuery] = useState<AuditQuery>({});
  const entries = useApi(() => api.audit(query), [session.plan.code, query.code, query.actor, query.from, query.to]);
  if (!hasModule(session, 'AUDIT') || (entries.error instanceof ApiError && entries.error.code === 'MODULE_LOCKED')) {
    return <LockedPanel module="AUDIT" error={entries.error} />;
  }
  return (
    <>
      <AuditFilters query={query} onChange={setQuery} />
      <ErrorNote error={entries.error} />
      <div className="table-card soft-card" data-testid="audit-table">
        <div className="table-caption"><span>{t('org.nav.audit')}</span><span>{t('platform.audit.count', { n: entries.data?.length ?? 0 })}</span></div>
        <table>
          <thead><tr><th>{t('org.audit.when')}</th><th>{t('org.audit.actor')}</th><th>{t('org.audit.action')}</th><th>{t('org.audit.detail')}</th></tr></thead>
          <tbody>
            {entries.data?.length ? entries.data.map(a => (
              <tr key={a.id}><td className="table-time">{formatDate(a.at, 'short')} {formatTime(a.at)}</td><td>{a.actor}</td><td>{t(`audit.${a.code}` as TKey)}</td><td>{a.detail}</td></tr>
            )) : <tr><td colSpan={4} className="muted">{entries.data ? t('platform.audit.empty') : t('common.loading')}</td></tr>}
          </tbody>
        </table>
      </div>
    </>
  );
}

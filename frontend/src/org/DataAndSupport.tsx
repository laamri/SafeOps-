import { useState } from 'react';
import { Download, LifeBuoy } from 'lucide-react';
import { api } from '../api';
import { formatDate, formatTime, useT } from '../i18n';
import { useApi } from '../shared/use-api';
import { ErrorNote, Pill, downloadText } from '../shared/ui';

const HOURS = [1, 4, 24, 72];

/**
 * ORG_ADMIN, every plan: the full export of the organization's data (always allowed, also
 * before a cancellation), and the support access the provider's staff need to read the
 * organization's data. Without an active grant they read nothing; every use is in the audit log.
 */
export function DataAndSupport() {
  const t = useT();
  const grants = useApi(() => api.supportGrants(), []);
  const [hours, setHours] = useState(24);
  const [error, setError] = useState<unknown>(null);
  const [exporting, setExporting] = useState(false);
  const active = (grants.data ?? []).find(g => g.active);

  const exportAll = () => {
    setError(null); setExporting(true);
    api.fullExport().then(json => downloadText(`tiko-export-${new Date().toISOString().slice(0, 10)}.json`, json)).catch(setError).finally(() => setExporting(false));
  };
  const grant = () => { setError(null); api.grantSupport(hours).catch(setError); };
  const revoke = (id: string) => { setError(null); api.revokeSupport(id).catch(setError); };

  return (
    <>
      <h2 className="sub-heading">{t('org.data.title')}</h2>
      <ErrorNote error={error ?? grants.error} />
      <section className="settings-card soft-card" data-testid="data-and-support">
        <div className="setting-row">
          <span><b>{t('org.data.exportTitle')}</b><small>{t('org.data.exportText')}</small></span>
          <button className="outline-action" onClick={exportAll} disabled={exporting} data-testid="full-export"><Download size={15} /> {exporting ? t('common.loading') : t('org.data.exportButton')}</button>
        </div>
        <div className="setting-row">
          <span><b><LifeBuoy size={15} /> {t('org.support.title')}</b><small>{t('org.support.text')}</small></span>
          {active
            ? <span className="tool-group"><Pill>{t('org.support.activeUntil', { date: formatDate(active.expiresAt, 'short'), time: formatTime(active.expiresAt) })}</Pill>
                <button className="outline-action" onClick={() => revoke(active.id)} data-testid="support-revoke">{t('org.support.revoke')}</button></span>
            : <span className="tool-group">
                <select className="plain-select" value={hours} onChange={e => setHours(Number(e.target.value))} aria-label={t('org.support.duration')}>
                  {HOURS.map(h => <option key={h} value={h}>{t('org.support.hours', { n: h })}</option>)}
                </select>
                <button className="btn-teal" onClick={grant} data-testid="support-grant">{t('org.support.grant')}</button>
              </span>}
        </div>
      </section>
      {!!grants.data?.length && (
        <div className="table-card soft-card" data-testid="support-grants">
          <table>
            <thead><tr><th>{t('org.support.grantedAt')}</th><th>{t('org.audit.actor')}</th><th>{t('org.support.expiresAt')}</th><th>{t('org.support.uses')}</th><th>{t('org.team.status')}</th></tr></thead>
            <tbody>
              {grants.data.map(g => (
                <tr key={g.id}>
                  <td className="table-time">{formatDate(g.grantedAt, 'short')} {formatTime(g.grantedAt)}</td>
                  <td>{g.grantedBy}</td>
                  <td className="table-time">{formatDate(g.expiresAt, 'short')} {formatTime(g.expiresAt)}</td>
                  <td>{g.uses}</td>
                  <td><Pill tone={g.active ? 'green' : 'gray'}>{t(g.active ? 'org.support.active' : g.revokedAt ? 'org.support.revoked' : 'org.support.expired')}</Pill></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <p className="muted small-print">{t('org.support.note')}</p>
    </>
  );
}

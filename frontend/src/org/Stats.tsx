import { useState } from 'react';
import { BarChart3, CheckCircle2, Clock3, Download, Ticket, UserX, Users } from 'lucide-react';
import { ApiError, api } from '../api';
import { addDays, today as todayInCasablanca } from '../clock';
import { formatDay, useT } from '../i18n';
import { useApi } from '../shared/use-api';
import { ErrorNote, LockedBadge, StatTile, downloadText, lowestPlanWith } from '../shared/ui';
import { LockedPanel, PageTools, hasModule, useOrg } from './OrgSpace';

/**
 * Statistics, counted by queue-service. Simple statistics (today) on every plan; full statistics
 * (per day and per queue over a period) need FULL_STATS. The page asks the server in any case:
 * on a plan without the module the server answers 403 MODULE_LOCKED, and that answer is shown.
 */
export function StatsPage() {
  const t = useT();
  const { session, plans } = useOrg();
  const today = todayInCasablanca();
  const [from, setFrom] = useState(addDays(today, -6));
  const [to, setTo] = useState(today);
  const [error, setError] = useState<unknown>(null);
  const simple = useApi(() => api.stats(), []);
  const role = session.user.role;
  const manager = role === 'MANAGER' || role === 'ORG_ADMIN';
  const full = useApi(() => (manager ? api.fullStats(undefined, from, to) : Promise.resolve(null)), [from, to, manager, session.plan.code]);
  const exportUnlocked = hasModule(session, 'EXPORT');
  const fullLocked = full.error instanceof ApiError && full.error.code === 'MODULE_LOCKED';

  const exportTickets = () => {
    setError(null);
    api.exportTickets(undefined, from, to).then(csv => downloadText(`tickets-${from}-${to}.csv`, csv)).catch(setError);
  };

  return (
    <>
      <ErrorNote error={simple.error} />
      {simple.data && (
        <div className="stat-grid" data-testid="simple-stats">
          <StatTile title={t('org.stats.tickets')} value={String(simple.data.ticketsToday)} sub={formatDay(simple.data.day)} icon={<Ticket size={18} />} />
          <StatTile title={t('org.dashboard.served')} value={String(simple.data.servedToday)} icon={<CheckCircle2 size={18} />} />
          <StatTile title={t('org.stats.noShow')} value={String(simple.data.noShowToday)} icon={<UserX size={18} />} />
          <StatTile title={t('org.dashboard.waiting')} value={String(simple.data.waiting)} icon={<Users size={18} />} />
        </div>
      )}
      {manager && (
        <>
          <h2 className="sub-heading">{t('org.stats.fullTitle')} {!hasModule(session, 'FULL_STATS') && <LockedBadge plan={lowestPlanWith('FULL_STATS', plans)} />}</h2>
          <PageTools>
            <label className="filter-date">{t('org.stats.from')} <input type="date" value={from} max={to} onChange={e => e.target.value && setFrom(e.target.value)} /></label>
            <label className="filter-date">{t('org.stats.to')} <input type="date" value={to} min={from} onChange={e => e.target.value && setTo(e.target.value)} /></label>
            <span className="tool-group">
              {/* stays clickable on a plan without EXPORT: the server's refusal is shown */}
              <button className="outline-action" onClick={exportTickets} data-testid="export-tickets"><Download size={15} /> {t('org.stats.exportTickets')}</button>
              {!exportUnlocked && <LockedBadge plan={lowestPlanWith('EXPORT', plans)} />}
            </span>
          </PageTools>
          <ErrorNote error={error} />
          {fullLocked ? <LockedPanel module="FULL_STATS" error={full.error} /> : <ErrorNote error={full.error} />}
          {full.data && (
            <div className="stats-columns" data-testid="full-stats">
              <div className="table-card soft-card">
                <div className="table-caption"><span><BarChart3 size={14} /> {t('org.stats.perDay')}</span>
                  <span>{full.data.busiestHour === null ? '' : t('org.stats.busiest', { hour: String(full.data.busiestHour).padStart(2, '0') })}</span></div>
                <table>
                  <thead><tr><th>{t('org.stats.day')}</th><th>{t('org.stats.tickets')}</th><th>{t('org.dashboard.served')}</th><th>{t('org.stats.noShow')}</th><th>{t('org.stats.wait')}</th></tr></thead>
                  <tbody>
                    {full.data.days.length ? full.data.days.map(d => (
                      <tr key={d.day}><td>{formatDay(d.day)}</td><td>{d.tickets}</td><td>{d.served}</td><td>{d.noShow}</td><td>{d.averageWaitMinutes === null ? '—' : t('common.minutes', { n: d.averageWaitMinutes })}</td></tr>
                    )) : <tr><td colSpan={5} className="muted">{t('org.stats.empty')}</td></tr>}
                  </tbody>
                </table>
              </div>
              <div className="table-card soft-card">
                <div className="table-caption"><span><Clock3 size={14} /> {t('org.stats.perQueue')}</span></div>
                <table>
                  <thead><tr><th>{t('org.stats.queue')}</th><th>{t('org.stats.tickets')}</th><th>{t('org.dashboard.served')}</th><th>{t('org.stats.wait')}</th></tr></thead>
                  <tbody>
                    {full.data.queues.length ? full.data.queues.map(q => (
                      <tr key={q.queueId}><td>{q.queueName}</td><td>{q.tickets}</td><td>{q.served}</td><td>{q.averageWaitMinutes === null ? '—' : t('common.minutes', { n: q.averageWaitMinutes })}</td></tr>
                    )) : <tr><td colSpan={4} className="muted">{t('org.stats.empty')}</td></tr>}
                  </tbody>
                </table>
              </div>
            </div>
          )}
        </>
      )}
    </>
  );
}

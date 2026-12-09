import { Link } from 'wouter';
import { ArrowRight, CalendarDays, CheckCircle2, List, Users } from 'lucide-react';
import { api } from '../api';
import { useT } from '../i18n';
import { useApi } from '../shared/use-api';
import { ErrorNote, QueueQrCode, StatTile } from '../shared/ui';
import { useOrg } from './OrgSpace';

export function DashboardPage() {
  const t = useT();
  const { sites, workspace } = useOrg();
  const stats = useApi(async () => {
    const reports = await Promise.all(sites.map(site => api.dashboard(site.id)));
    return {
      waiting: reports.reduce((total, item) => total + item.waiting, 0),
      servedToday: reports.some(item => item.servedToday === null) ? null :
        reports.reduce((total, item) => total + (item.servedToday ?? 0), 0),
      appointmentsToday: reports.reduce((total, item) => total + item.appointmentsToday, 0),
      openQueues: reports.reduce((total, item) => total + item.openQueues, 0),
    };
  }, [sites]);
  const queues = useApi(async () => (await Promise.all(sites.map(site => api.queues(site.id)))).flat(), [sites]);
  return (
    <>
      <ErrorNote error={stats.error} />
      {stats.data && (
        <div className="stat-grid">
          <StatTile title={t('org.dashboard.waiting')} value={String(stats.data.waiting)} icon={<Users size={18} />} />
          <StatTile title={t('org.dashboard.served')} value={stats.data.servedToday === null ? '—' : String(stats.data.servedToday)} icon={<CheckCircle2 size={18} />} />
          <StatTile title={t('org.dashboard.appointments')} value={String(stats.data.appointmentsToday)} icon={<CalendarDays size={18} />} />
          <StatTile title={t('org.dashboard.openQueues')} value={String(stats.data.openQueues)} icon={<List size={18} />} />
        </div>
      )}
      <section className="soft-card links-card">
        <div className="counter-section-head"><div><div className="label">{t('org.dashboard.linksEyebrow')}</div><h2>{t('org.dashboard.linksTitle')}</h2></div></div>
        <p className="muted">{t('org.dashboard.linksText')}</p>
        {workspace && <Link href={'/o/' + workspace.tenantSlug} className="btn-light">{t('org.workspace.publicLink')}</Link>}
        <div className="public-links">
          {(queues.data ?? []).some(q => !q.publicCode) && <p className="muted small-print" data-testid="public-links-later">{t('org.dashboard.linksLater')}</p>}
          {(queues.data ?? []).filter(q => q.publicCode).map(q => (
            <div className="public-link-row" key={q.id}>
              <QueueQrCode code={q.publicCode} size={88} />
              <span><b>{q.name}</b><small>/queue/{q.publicCode}</small></span>
              <Link href={`/queue/${q.publicCode}`} className="text-link">{t('org.dashboard.openPublic')} <ArrowRight size={14} /></Link>
            </div>
          ))}
        </div>
      </section>
    </>
  );
}

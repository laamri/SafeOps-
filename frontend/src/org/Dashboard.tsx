import { Link } from 'wouter';
import { ArrowRight, CalendarDays, CheckCircle2, List, Users } from 'lucide-react';
import { api } from '../api';
import { useT } from '../i18n';
import { useApi } from '../shared/use-api';
import { ErrorNote, StatTile } from '../shared/ui';
import { QrCode, publicQueueUrl } from '../shared/qr';
import { useOrg } from './OrgSpace';

export function DashboardPage() {
  const t = useT();
  const { site } = useOrg();
  const siteId = site!.id;
  const stats = useApi(() => api.dashboard(siteId), [siteId]);
  const queues = useApi(() => api.queues(siteId), [siteId]);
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
        <div className="public-links">
          {(queues.data ?? []).filter(q => q.publicCode).map(q => (
            <div className="public-link-row" key={q.id}>
              <QrCode value={publicQueueUrl(q.publicCode)} size={72} label={q.name} />
              <span><b>{q.name}</b><small>/q/{q.publicCode}</small></span>
              <Link href={`/q/${q.publicCode}`} className="text-link">{t('org.dashboard.openPublic')} <ArrowRight size={14} /></Link>
            </div>
          ))}
        </div>
      </section>
    </>
  );
}

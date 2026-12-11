import { useState } from 'react';
import { Link } from 'wouter';
import { CalendarDays, Check, Download, X } from 'lucide-react';
import { api, type Appointment, type AppointmentStatus } from '../api';
import { formatDate, formatTime, useT, type TKey } from '../i18n';
import { useApi } from '../shared/use-api';
import { Button, ErrorNote, LockedBadge, Pill, downloadText, lowestPlanWith, type Tone } from '../shared/ui';
import { PageTools, hasModule, useOrg } from './OrgSpace';

const FILTERS = ['ALL', 'BOOKED', 'COMPLETED', 'NO_SHOW', 'CANCELLED'] as const;
const TONES: Record<AppointmentStatus, Tone> = { BOOKED: 'green', COMPLETED: 'gray', NO_SHOW: 'red', CANCELLED: 'gray' };

export function AppointmentsPage() {
  const t = useT();
  const { sites, session, plans, workspace } = useOrg();
  const list = useApi(async () => (await Promise.all(sites.map(site => api.siteAppointments(site.id))))
    .flat().sort((first, second) => Date.parse(first.startsAt) - Date.parse(second.startsAt)), [sites]);
  const [filter, setFilter] = useState<(typeof FILTERS)[number]>('ALL');
  const [selected, setSelected] = useState<Appointment | null>(null);
  const [arrivalBusy, setArrivalBusy] = useState(false);
  const [arrived, setArrived] = useState<{ appointment: string; ticket: string } | null>(null);
  const [error, setError] = useState<unknown>(null);
  const role = session.user.role;
  const canExport = role === 'MANAGER' || role === 'ORG_ADMIN';
  const exportUnlocked = hasModule(session, 'EXPORT');
  const rows = (list.data ?? []).filter(a => filter === 'ALL' || a.status === filter);

  const decide = (a: Appointment, kind: 'complete' | 'noShow') => {
    setError(null);
    (kind === 'complete' ? api.completeAppointment(a.id) : api.noShowAppointment(a.id)).then(() => setSelected(null)).catch(setError);
  };
  const exportCsv = async () => {
    setError(null);
    try {
      const parts = await Promise.all(sites.map(site => api.exportAppointments(site.id)));
      const csv = parts.map((part, index) => index === 0 ? part.trimEnd() : part.slice(part.indexOf('\n') + 1).trimEnd())
        .filter(Boolean).join('\n');
      downloadText('rendez-vous.csv', csv);
    } catch (failure) {
      setError(failure);
    }
  };

  return (
    <>
      <ErrorNote error={error ?? list.error} />
      <PageTools>
        {FILTERS.map(f => <button key={f} onClick={() => setFilter(f)} className={filter === f ? 'selected' : ''}>{t(f === 'ALL' ? 'org.appointments.all' : `appointment.status.${f}` as TKey)}</button>)}
        <div className="filter-date"><CalendarDays size={15} /> {t('org.appointments.count', { n: rows.length })}</div>
        {/* stays clickable on a plan without EXPORT: the server refuses it (403 MODULE_LOCKED) and says so */}
        {canExport && <span className="tool-group"><button className="outline-action" onClick={exportCsv} data-testid="export-appointments"><Download size={15} /> {t('org.appointments.export')}</button>{!exportUnlocked && <LockedBadge plan={lowestPlanWith('EXPORT', plans)} />}</span>}
      </PageTools>
      <div className="table-card soft-card">
        <div className="table-caption"><span>{t('org.nav.appointments')}</span><span>{workspace?.name ?? session.org.name}</span></div>
        <table>
          <thead><tr><th>{t('org.appointments.when')}</th><th>{t('org.appointments.customer')}</th><th>{t('org.appointments.reason')}</th><th>{t('org.appointments.status')}</th></tr></thead>
          <tbody>
            {rows.length ? rows.map(a => (
              <tr key={a.id} onClick={() => setSelected(a)} className="clickable-row">
                <td className="table-time">{formatDate(a.startsAt, 'short')} · {formatTime(a.startsAt)}</td>
                <td>{a.customerName ? <><span className="table-avatar">{a.customerName.slice(0, 2).toUpperCase()}</span>{a.customerName}<small className="cell-sub">{a.email}</small></> : '—'}</td>
                <td>{a.reason}<small className="cell-sub">{a.queueName}</small></td>
                <td><Pill tone={TONES[a.status]}>{t(`appointment.status.${a.status}` as TKey)}</Pill></td>
              </tr>
            )) : <tr><td colSpan={4} className="muted">{list.data ? t('org.appointments.empty') : t('common.loading')}</td></tr>}
          </tbody>
        </table>
      </div>
      <section className="settings-card soft-card reminder-card">
        <div className="setting-row">
          <span><b>{t('org.appointments.remindersTitle')}</b><small>{t('org.appointments.remindersText')}</small></span>
          {/* sent by appointment-service every hour, for the next 24 hours, once (plan module REMINDERS) */}
          {hasModule(session, 'REMINDERS') ? <Pill>{t('org.appointments.remindersOn')}</Pill> : <LockedBadge plan={lowestPlanWith('REMINDERS', plans)} />}
        </div>
        <div className="setting-row"><span><b>{t('module.SMS')}</b><small>{t('org.appointments.smsText')}</small></span><LockedBadge plan={null} /></div>
      </section>
      {selected && (
        <div className="drawer-backdrop" onClick={() => setSelected(null)}>
          <aside className="detail-drawer" onClick={e => e.stopPropagation()}>
            <div className="drawer-top"><div className="label">{t('org.appointments.drawer')}</div><button className="icon-button" onClick={() => setSelected(null)} aria-label={t('common.close')}><X size={17} /></button></div>
            <Pill tone={TONES[selected.status]}>{t(`appointment.status.${selected.status}` as TKey)}</Pill>
            <h2>{selected.customerName || '—'}</h2>
            <p>{selected.reason} · {selected.queueName}</p>
            <div className="drawer-fact"><CalendarDays size={16} /> {formatDate(selected.startsAt)} · {formatTime(selected.startsAt)}</div>
            <div className="drawer-fact">{selected.email}</div>
            {arrived?.appointment === selected.id && <Link className="btn-light" href={'/ticket/' + arrived.ticket}>Voir le ticket enregistré</Link>}
            {canExport && selected.status === 'BOOKED' && !session.user.readOnly && arrived?.appointment !== selected.id &&
              <Button kind="light" disabled={arrivalBusy} onClick={async () => {
                setArrivalBusy(true);
                setError(null);
                try {
                  const booking = await api.assistedAppointmentArrival(selected.id);
                  if (booking.ticketId) setArrived({ appointment: selected.id, ticket: booking.ticketId });
                } catch (failure) {
                  setError(failure);
                } finally {
                  setArrivalBusy(false);
                }
              }}>Enregistrer l’arrivée à l’accueil</Button>}
            {selected.status === 'BOOKED'
              ? <div className="drawer-actions"><Button kind="teal" onClick={() => decide(selected, 'complete')}><Check size={16} /> {t('org.appointments.complete')}</Button><button className="outline-action" onClick={() => decide(selected, 'noShow')}>{t('org.appointments.noShow')}</button></div>
              : <p className="muted">{t('org.appointments.closed')}</p>}
          </aside>
        </div>
      )}
    </>
  );
}

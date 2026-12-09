import { useState } from 'react';
import { api, type Site, type WeeklyHours } from '../api';
import { useT } from '../i18n';
import { Modal } from '../shared/ui';
import { useApi } from '../shared/use-api';

export function ScheduleEditor({ site, onClose }: { site: Site; onClose: () => void }) {
  const t = useT();
  const saved = useApi(() => api.siteHours(site.id), [site.id]);
  const [draft, setDraft] = useState<WeeklyHours[] | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const intervals = draft ?? saved.data ?? [];
  const weekday = new Intl.DateTimeFormat('fr-FR', { weekday: 'long', timeZone: 'UTC' });

  async function save() {
    if (!saved.data) return;
    setBusy(true);
    setError(null);
    try {
      await api.saveSiteHours(site.id, intervals);
      onClose();
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  function change(index: number, row: Partial<WeeklyHours>) {
    setDraft(intervals.map((value, position) => position === index ? { ...value, ...row } : value));
  }

  return <Modal eyebrow={site.name} title={t('org.sites.bookingSchedule')} onClose={onClose}
    onSubmit={save} submitLabel={t('common.save')} busy={busy || !saved.data} error={error ?? saved.error}>
    <p>{t('org.sites.bookingScheduleHelp')}</p>
    {saved.data && intervals.map((item, index) => (
      <fieldset key={index}>
        <label>{t('org.sites.weekday')}
          <select value={item.dayOfWeek} onChange={event => change(index, { dayOfWeek: Number(event.target.value) })}>
            {[1, 2, 3, 4, 5, 6, 7].map(day => <option key={day} value={day}>
              {weekday.format(new Date(Date.UTC(2026, 0, 4 + day)))}
            </option>)}
          </select>
        </label>
        <label>{t('org.sites.opensAt')}<input type="time" value={item.opensAt} required
          onChange={event => change(index, { opensAt: event.target.value })} /></label>
        <label>{t('org.sites.closesAt')}<input type="time" value={item.closesAt} required
          onChange={event => change(index, { closesAt: event.target.value })} /></label>
        <button type="button" className="outline-action" onClick={() =>
          setDraft(intervals.filter((_, position) => position !== index))}>{t('common.delete')}</button>
      </fieldset>
    ))}
    <button type="button" className="btn-light" disabled={!saved.data || intervals.length >= 28} onClick={() =>
      setDraft([...intervals, { dayOfWeek: 1, opensAt: '09:00', closesAt: '17:00' }])}>{t('org.sites.addInterval')}</button>
  </Modal>;
}

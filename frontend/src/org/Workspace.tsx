import { useState, type FormEvent } from 'react';
import { DomainSettings } from './DomainSettings';
import { api, type WorkspaceSettings } from '../api';
import { useT } from '../i18n';
import { ErrorNote, LockedBadge, lowestPlanWith } from '../shared/ui';
import { hasModule, useOrg } from './OrgSpace';
import { ScheduleEditor } from './ScheduleEditor';

export function WorkspacePage() {
  const t = useT();
  const { workspace, session, plans, site } = useOrg();
  const [busy, setBusy] = useState(false);
  const [saved, setSaved] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [schedule, setSchedule] = useState(() => new URLSearchParams(window.location.search).get('calendar') === '1');
  const branding = hasModule(session, 'BRANDING');

  if (!workspace) return <p>{t('org.workspace.unavailable')}</p>;
  const current = workspace;

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const fields = new FormData(event.currentTarget);
    const value = (name: keyof WorkspaceSettings) => String(fields.get(name) ?? current[name]);
    setBusy(true);
    setSaved(false);
    setError(null);
    try {
      await api.saveWorkspace({
        name: value('name'), logoUrl: value('logoUrl'), color: value('color'),
        contactEmail: value('contactEmail'), contactPhone: value('contactPhone'), address: value('address'),
        opensAt: value('opensAt'), closesAt: value('closesAt'),
      });
      setSaved(true);
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  return <section className="soft-card book-card">
    <form className="booking-form" onSubmit={save}>
      <p>{t('org.workspace.publicFields')}</p>
      <label>{t('org.workspace.displayName')}<input name="name" required maxLength={120} defaultValue={current.name} /></label>
      <label>{t('org.workspace.logo')}<input name="logoUrl" type="url" maxLength={600} disabled={!branding} defaultValue={current.logoUrl} /></label>
      <label>{t('org.sites.color')}<input name="color" type="color" disabled={!branding} defaultValue={current.color} /></label>
      {!branding && <LockedBadge plan={lowestPlanWith('BRANDING', plans)} />}
      <label>{t('org.workspace.email')}<input name="contactEmail" type="email" maxLength={254} defaultValue={current.contactEmail} /></label>
      <label>{t('org.workspace.phone')}<input name="contactPhone" type="tel" maxLength={40} defaultValue={current.contactPhone} /></label>
      <label>{t('org.sites.address')}<input name="address" maxLength={200} defaultValue={current.address} /></label>
      <label>{t('org.sites.opensAt')}<input name="opensAt" type="time" required defaultValue={current.opensAt} /></label>
      <label>{t('org.sites.closesAt')}<input name="closesAt" type="time" required defaultValue={current.closesAt} /></label>
      <ErrorNote error={error} />
      {saved && <p role="status">{t('org.workspace.saved')}</p>}
      <button className="btn-dark" disabled={busy || session.user.readOnly}>{t(busy ? 'common.saving' : 'common.save')}</button>
    </form>
    <DomainSettings slug={current.tenantSlug} />
    {site && !site.readOnly && <button className="btn-light" onClick={() => setSchedule(true)}>{t('org.sites.bookingSchedule')}</button>}
    {schedule && site && <ScheduleEditor site={{ ...site, name: current.name }} onClose={() => setSchedule(false)} />}
  </section>;
}

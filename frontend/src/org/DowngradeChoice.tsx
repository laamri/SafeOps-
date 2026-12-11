/**
 * After a downgrade beyond the new limits: the ORG_ADMIN chooses which sites and staff stay
 * active. The others become read-only (kept, visible, no writes, closed to customers); nothing
 * is deleted. Shown while the choice is required, and whenever something is read-only (to swap).
 */
import { useEffect, useState } from 'react';
import { Lock } from 'lucide-react';
import { api, type DowngradeChoice } from '../api';
import { useT, type TKey } from '../i18n';
import { useApi } from '../shared/use-api';
import { ErrorNote, Pill, planName } from '../shared/ui';
import { useOrg } from './OrgSpace';

export function DowngradeChoicePanel() {
  const { session } = useOrg();
  const choice = useApi(() => api.downgradeChoice(), [session.plan.code, session.org.selectionRequired]);
  const c = choice.data;
  if (session.user.role !== 'ORG_ADMIN' || !c) return null;
  if (!c.required && !c.sites.some(s => s.readOnly) && !c.staff.some(s => s.readOnly)) return null;
  return <ChoiceForm key={`${c.plan}-${c.required}`} choice={c} />;
}

function ChoiceForm({ choice }: { choice: DowngradeChoice }) {
  const t = useT();
  const [sites, setSites] = useState(() => choice.sites.filter(s => !s.readOnly).map(s => s.id));
  const [staff, setStaff] = useState(() => choice.staff.filter(s => !s.readOnly).map(s => s.id));
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const youId = choice.staff.find(s => s.you)?.id;
  useEffect(() => { if (youId && !staff.includes(youId)) setStaff(list => [...list, youId]); }, [youId, staff]);

  const toggle = (list: string[], set: (v: string[]) => void, id: string) => set(list.includes(id) ? list.filter(x => x !== id) : [...list, id]);
  const tooManySites = choice.maxSites !== null && sites.length > choice.maxSites;
  const tooManyStaff = choice.maxStaff !== null && staff.length > choice.maxStaff;
  const confirm = () => {
    setBusy(true); setError(null);
    api.confirmChoice(sites, staff).catch(setError).finally(() => setBusy(false));
  };
  const limit = (n: number | null) => (n === null ? t('common.unlimited') : String(n));

  return (
    <section className="soft-card choice-card" data-testid="downgrade-choice">
      <div className="label">{t('org.choice.eyebrow')}</div>
      <h2>{t(choice.required ? 'org.choice.titleRequired' : 'org.choice.title', { plan: planName(t, choice.plan) })}</h2>
      <p className="muted">{t('org.choice.text')}</p>
      <div className="choice-columns">
        <fieldset className="choice-list">
          <legend>{t('org.choice.sites', { n: sites.length, max: limit(choice.maxSites) })}</legend>
          {choice.sites.map(s => (
            <label key={s.id} className="choice-inline">
              <input type="checkbox" checked={sites.includes(s.id)} onChange={() => toggle(sites, setSites, s.id)} data-testid={`choice-site-${s.id}`} />
              {s.name}{!sites.includes(s.id) && <Pill tone="amber">{t('org.readOnly')}</Pill>}
            </label>
          ))}
        </fieldset>
        <fieldset className="choice-list">
          <legend>{t('org.choice.staff', { n: staff.length, max: limit(choice.maxStaff) })}</legend>
          {choice.staff.map(s => (
            <label key={s.id} className="choice-inline">
              <input type="checkbox" checked={staff.includes(s.id)} disabled={s.you} onChange={() => toggle(staff, setStaff, s.id)} data-testid={`choice-staff-${s.id}`} />
              {s.name} <small className="cell-sub inline-sub">{t(`role.${s.role}` as TKey)}</small>
              {s.you && <Lock size={12} aria-label={t('org.choice.youStay')} />}
              {!staff.includes(s.id) && <Pill tone="amber">{t('org.readOnly')}</Pill>}
            </label>
          ))}
        </fieldset>
      </div>
      {(tooManySites || tooManyStaff) && <p className="safe-note" role="alert">{t('error.PLAN_LIMIT')}</p>}
      <ErrorNote error={error} />
      <p className="muted small-print">{t('org.choice.nothingDeleted')}</p>
      <button className="btn-dark" disabled={busy || tooManySites || tooManyStaff || !sites.length} onClick={confirm} data-testid="choice-confirm">{t('org.choice.confirm')}</button>
    </section>
  );
}

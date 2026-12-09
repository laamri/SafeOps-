import { useState } from 'react';
import { Plus, Users } from 'lucide-react';
import { api, type Role, type StaffMember } from '../api';
import { useT, type TKey } from '../i18n';
import { useApi } from '../shared/use-api';
import { ConfirmDialog, ErrorNote, LockedBadge, Modal, Pill, lowestPlanWith } from '../shared/ui';
import { PageTools, hasModule, useOrg } from './OrgSpace';

/** An invitation creates an AGENT or a MANAGER (MANAGER: Pro and Multi-sites). An ORG_ADMIN is promoted, never invited. */
const INVITABLE: Role[] = ['AGENT', 'MANAGER'];
const ROLES: Role[] = ['AGENT', 'MANAGER', 'ORG_ADMIN'];

export function TeamPage() {
  const t = useT();
  const { session, sites, plans } = useOrg();
  const team = useApi(() => api.staff(), [session.plan.code, session.user.role]);
  const [inviting, setInviting] = useState(false);
  const [role, setRole] = useState<Role>('AGENT');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [formError, setFormError] = useState<unknown>(null);
  const [invited, setInvited] = useState<string | null>(null);
  const [removing, setRemoving] = useState<StaffMember | null>(null);
  const isAdmin = session.user.role === 'ORG_ADMIN';
  const managerUnlocked = hasModule(session, 'MANAGER_ROLE');
  // what the plan limit counts: active members who are not ORG_ADMIN (the server counts the same)
  const active = (team.data ?? []).filter(m => m.active && !m.readOnly && m.role !== 'ORG_ADMIN').length;
  const max = session.plan.maxStaff;

  const invite = (data: FormData) => {
    setBusy(true); setFormError(null);
    api.sendStaffInvite({ name: String(data.get('name') ?? ''), email: String(data.get('email') ?? ''), role, siteIds: sites.filter(site => !site.readOnly).map(site => site.id) })
      .then(() => { setInviting(false); setInvited(String(data.get('email') ?? '')); }).catch(setFormError).finally(() => setBusy(false));
  };

  const changeRole = (m: StaffMember, to: Role) => {
    setError(null);
    const siteIds = sites.filter(site => to === 'ORG_ADMIN' || !site.readOnly).map(site => site.id);
    api.changeStaffRole(m.id, to, siteIds).catch(setError);
  };
  const remove = () => {
    const m = removing;
    setRemoving(null); setError(null);
    if (m) api.removeStaff(m.id).catch(setError);
  };

  return (
    <>
      <ErrorNote error={error ?? team.error} />
      {invited && (
        <div className="status-banner amber" role="status" data-testid="invited">
          <span>Invitation enregistrée pour {invited}.</span>
          <button className="text-link" onClick={() => setInvited(null)}>{t('common.close')}</button>
        </div>
      )}
      <PageTools>
        <div className="filter-date"><Users size={15} /> {t('org.team.usage', { used: active, max: max === null ? t('common.unlimited') : max })}</div>
        {isAdmin && <button className="btn-teal" onClick={() => { setFormError(null); setRole('AGENT'); setInviting(true); }}><Plus size={16} /> {t('org.team.invite')}</button>}
      </PageTools>
      <div className="table-card soft-card">
        <div className="table-caption"><span>{t('org.nav.team')}</span><span>{session.org.name}</span></div>
        <table>
          <thead><tr><th>{t('org.team.name')}</th><th>{t('org.team.role')}</th><th>{t('org.team.status')}</th>{isAdmin && <th />}</tr></thead>
          <tbody>
            {(team.data ?? []).map(m => (
              <tr key={m.id}>
                <td><span className="table-avatar">{m.name.slice(0, 2).toUpperCase()}</span>{m.name}{m.you && <small className="cell-sub">{t('org.team.you')}</small>}<small className="cell-sub">{m.email}</small></td>
                <td>{isAdmin && !m.you
                  ? <select className="plain-select" value={m.role} onChange={e => changeRole(m, e.target.value as Role)} aria-label={t('org.team.role')} data-testid={`role-${m.id}`}>
                      {ROLES.map(r => <option key={r} value={r}>{t(`role.${r}` as TKey)}{r === 'MANAGER' && !managerUnlocked ? ` (${t('module.includedIn', { plan: t('plan.PRO') })})` : ''}</option>)}
                    </select>
                  : t(`role.${m.role}` as TKey)}</td>
                <td><Pill tone={m.active && !m.readOnly ? 'green' : 'amber'}>{t(!m.active ? 'org.team.inactive' : m.readOnly ? 'org.readOnly' : 'org.team.active')}</Pill></td>
                {isAdmin && <td className="row-actions">{!m.you && <>
                  <button className="text-link" onClick={() => { setError(null); api.setStaffActive(m.id, !m.active).catch(setError); }}>{t(m.active ? 'org.team.deactivate' : 'org.team.reactivate')}</button>
                  <button className="text-link danger-link" onClick={() => setRemoving(m)} data-testid={`remove-${m.id}`}>{t('org.team.remove')}</button>
                </>}</td>}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p className="muted small-print">{t('org.team.lastAdminNote')} {t('org.plan.adminsNotCounted')}</p>
      {removing && <ConfirmDialog title={t('org.team.removeTitle', { name: removing.name })} message={t('org.team.removeText')} confirm={t('org.team.remove')} onClose={() => setRemoving(null)} onConfirm={remove} />}
      {inviting && (
        <Modal eyebrow={t('org.eyebrow')} title={t('org.team.invite')} onClose={() => setInviting(false)} onSubmit={invite} submitLabel={t('org.team.send')} busy={busy} error={formError}>
          <label>{t('org.team.name')}<input required name="name" /></label>
          <label>{t('org.team.email')}<input required type="email" name="email" /></label>
          <fieldset className="choice-list">
            <legend>{t('org.team.role')}</legend>
            {INVITABLE.map(r => (
              <label key={r} className="choice-inline">
                <input type="radio" name="role" checked={role === r} onChange={() => setRole(r)} />
                {t(`role.${r}` as TKey)}
                {r === 'MANAGER' && !managerUnlocked && <LockedBadge plan={lowestPlanWith('MANAGER_ROLE', plans)} />}
              </label>
            ))}
          </fieldset>
          <p className="muted small-print">{t('org.team.adminAllSites')}</p>
        </Modal>
      )}
    </>
  );
}

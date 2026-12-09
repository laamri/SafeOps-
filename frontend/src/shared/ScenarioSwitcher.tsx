/**
 * PROTOTYPE panel: change the plan, the status, the role and the organization type of the current
 * organization, to see every screen state. It stands in for the platform (Stripe webhook, daily
 * job, SUPER_ADMIN). It goes away with the real backend.
 */
import { useState } from 'react';
import { Link } from 'wouter';
import { FlaskConical, RotateCcw, X } from 'lucide-react';
import { ORG_STATUSES, ORG_TYPES, PLAN_CODES, ROLES, api, type Scenario } from '../api';
import { useT, type TKey } from '../i18n';
import { useApi } from './use-api';
import { planName } from './ui';
import { canChangePlan } from '../org/billing-rules';

const STORAGE_KEY = 'tiko-prototype-panel-open';
const readOpen = () => { try { return localStorage.getItem(STORAGE_KEY) === '1'; } catch { return false; } };
const writeOpen = (open: boolean) => { try { localStorage.setItem(STORAGE_KEY, open ? '1' : '0'); } catch { /* ignore */ } };

export function ScenarioSwitcher() {
  const t = useT();
  const [open, setOpen] = useState(readOpen);
  const scenario = useApi(() => api.prototype.scenario(), []);
  const toggle = (value: boolean) => { setOpen(value); writeOpen(value); };
  const set = (patch: Partial<Scenario>) => { void api.prototype.setScenario(patch); };
  const s = scenario.data;

  if (!open) {
    return <button className="proto-switcher-button" onClick={() => toggle(true)} data-testid="scenario-open"><FlaskConical size={16} /> {t('proto.panel.button')}</button>;
  }
  return (
    <aside className="proto-switcher" aria-label={t('proto.panel.title')} data-testid="scenario-panel">
      <div className="proto-switcher-head">
        <span><FlaskConical size={16} /> <b>{t('proto.panel.title')}</b></span>
        <button className="icon-button" onClick={() => toggle(false)} aria-label={t('common.close')}><X size={16} /></button>
      </div>
      <p className="proto-switcher-hint">{t('proto.panel.hint')}</p>
      {s && (
        <div className="proto-switcher-fields">
          <label>{t('proto.panel.type')}
            <select value={s.orgType} onChange={e => set({ orgType: e.target.value as Scenario['orgType'] })} data-testid="scenario-type">
              {ORG_TYPES.map(type => <option key={type} value={type}>{t(`orgType.${type}` as TKey)}</option>)}
            </select>
          </label>
          <label>{t('proto.panel.plan')}
            <select value={s.plan} disabled={!canChangePlan(s)} onChange={e => set({ plan: e.target.value as Scenario['plan'] })} data-testid="scenario-plan">
              {PLAN_CODES.map(code => <option key={code} value={code}>{planName(t, code)}</option>)}
            </select>
            {!canChangePlan(s) && <small className="proto-switcher-hint">{t('proto.panel.planBlocked')}</small>}
          </label>
          <label>{t('proto.panel.status')}
            <select value={s.status} onChange={e => set({ status: e.target.value as Scenario['status'] })} data-testid="scenario-status">
              {ORG_STATUSES.map(status => <option key={status} value={status}>{t(`status.${status}` as TKey)}</option>)}
            </select>
          </label>
          {s.status === 'SUSPENDED' && (
            <label>{t('proto.panel.reason')}
              <select value={s.suspensionReason ?? 'UNPAID'} onChange={e => set({ suspensionReason: e.target.value as 'UNPAID' | 'MANUAL' })} data-testid="scenario-reason">
                <option value="UNPAID">{t('suspension.UNPAID')}</option>
                <option value="MANUAL">{t('suspension.MANUAL')}</option>
              </select>
            </label>
          )}
          <label>{t('proto.panel.role')}
            <select value={s.role} onChange={e => set({ role: e.target.value as Scenario['role'] })} data-testid="scenario-role">
              {ROLES.map(role => <option key={role} value={role}>{t(`role.${role}` as TKey)}</option>)}
            </select>
          </label>
        </div>
      )}
      <nav className="proto-switcher-links">
        <Link href="/">{t('proto.panel.goLanding')}</Link>
        <Link href="/signup">{t('proto.panel.goSignup')}</Link>
        <Link href="/app/dashboard">{t('proto.panel.goOrg')}</Link>
        <Link href="/q/k7p2xq">{t('proto.panel.goQueue')}</Link>
        <Link href="/platform">{t('proto.panel.goPlatform')}</Link>
      </nav>
      <button className="proto-switcher-reset" onClick={() => { void api.prototype.reset(); }}><RotateCcw size={14} /> {t('proto.panel.reset')}</button>
    </aside>
  );
}

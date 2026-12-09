import { useEffect, useState } from 'react';
import { useSearch } from 'wouter';
import { Check, CreditCard, LoaderCircle, ShieldCheck } from 'lucide-react';
import { api, OPTIONAL_MODULES, type Invoice, type OrgStatus, type PlanChange, type PlanCode } from '../api';
import { formatDay, useT, type TKey } from '../i18n';
import { serverChanged } from '../http';
import { useApi } from '../shared/use-api';
import { Button, ConfirmDialog, ErrorNote, LockedBadge, Pill, planName, type Tone } from '../shared/ui';
import { hasModule, useOrg } from './OrgSpace';
import { DataAndSupport } from './DataAndSupport';
import { DowngradeChoicePanel } from './DowngradeChoice';

export const STATUS_TONE: Record<OrgStatus, Tone> = { PENDING_PAYMENT: 'amber', ACTIVE: 'green', PAST_DUE: 'amber', SUSPENDED: 'red', CANCELLED: 'gray' };
const INVOICE_TONE: Record<Invoice['status'], Tone> = { OPEN: 'amber', PAID: 'green', VOID: 'gray' };

/** Centimes of MAD as shown; null = price to be confirmed (plan prices are not decided). */
function useMoney() {
  const t = useT();
  return (minor: number | null) => (minor === null ? t('plan.priceTbc') : t('billing.amount', { amount: (minor / 100).toFixed(2) }));
}

/**
 * The organization's plan and billing, on the real backend. Every status, date and amount comes
 * from the server (its Africa/Casablanca clock); this page computes none of them.
 */
export function PlanPage() {
  const t = useT();
  const money = useMoney();
  const { session, plans } = useOrg();
  const { plan } = session;
  const billing = useApi(() => api.billing(), []);
  const search = new URLSearchParams(useSearch());
  const backFromPayment = search.get('return') === 'payment';
  const [error, setError] = useState<unknown>(null);
  const [done, setDone] = useState<PlanChange | null>(null);
  const [preview, setPreview] = useState<PlanChange | null>(null);
  const [paying, setPaying] = useState(false);
  const [confirmCancel, setConfirmCancel] = useState(false);
  const b = billing.data;

  // back from the payment page: the provider's signed event may take a few seconds
  const waiting = backFromPayment && !!b && b.invoices.some(i => i.status === 'OPEN');
  useEffect(() => {
    if (!waiting) return;
    const timer = setInterval(() => serverChanged(), 3000);
    const stop = setTimeout(() => clearInterval(timer), 60000);
    return () => { clearInterval(timer); clearTimeout(stop); };
  }, [waiting]);

  if (billing.error) return <ErrorNote error={billing.error} />;
  if (!b) return <p className="muted">{t('common.loading')}</p>;

  const pay = () => { setError(null); setPaying(true); api.payNow().catch(e => { setError(e); setPaying(false); }); };
  const ask = (code: PlanCode) => { setError(null); setDone(null); api.previewPlanChange(code).then(setPreview).catch(setError); };
  const change = () => {
    const target = preview;
    setPreview(null);
    if (target) api.changePlan(target.plan).then(setDone).catch(setError);
  };
  const cancellation = (cancel: boolean) => { setError(null); setConfirmCancel(false); api.setCancellation(cancel).catch(setError); };

  return (
    <>
      {b.status !== 'SUSPENDED' && <DowngradeChoicePanel />}
      <ErrorNote error={error} />
      {waiting && <p className="inline-confirm" role="status" data-testid="payment-confirming"><LoaderCircle size={15} className="spin" /> {t('billing.confirming')}</p>}
      <div className="offer-page">
        <div className="offer-card soft-card" data-testid="billing-card">
          <div className="offer-top"><div><div className="label">{t('org.plan.current')}</div><h2>{planName(t, b.plan)}</h2></div><Pill tone={STATUS_TONE[b.status]}>{t(`status.${b.status}` as TKey)}</Pill></div>
          <div className="offer-price">{plan.monthlyPrice === null ? t('plan.priceTbc') : t('plan.pricePerMonth', { price: plan.monthlyPrice })}</div>
          {b.dueDate && b.status !== 'CANCELLED' && <p>{t(b.cancelAtPeriodEnd ? 'billing.endsOn' : 'org.plan.dueDate', { date: formatDay(b.dueDate) })}</p>}
          {b.pendingPlan && b.pendingFrom && <p className="muted">{t('org.plan.pending', { plan: planName(t, b.pendingPlan), date: formatDay(b.pendingFrom) })}</p>}
          {b.status === 'SUSPENDED' && <p className="muted">{t(b.suspensionReason === 'MANUAL' ? 'org.banner.suspendedManual' : 'org.banner.suspendedUnpaid')}</p>}
          {b.canPay && <Button kind="teal" onClick={pay} disabled={paying} testId="billing-pay"><CreditCard size={16} /> {paying ? t('org.plan.paying') : t('billing.pay')}</Button>}
          <div className="quota-row"><div><b>{t('org.plan.sites')}</b><span>{plan.maxSites ?? t('common.unlimited')}</span></div></div>
          <div className="quota-row"><div><b>{t('org.plan.staff')}</b><span>{plan.maxStaff ?? t('common.unlimited')}</span></div><small className="muted">{t('org.plan.adminsNotCounted')}</small></div>
          <ul className="module-list">
            {OPTIONAL_MODULES.map(m => (
              <li key={m}>{hasModule(session, m) ? <Check size={15} className="teal-text" /> : <span className="module-off">—</span>}{t(`module.${m}` as TKey)}{m === 'SMS' && <LockedBadge plan={null} />}</li>
            ))}
          </ul>
        </div>
        <div className="offer-note"><ShieldCheck size={18} /><span>{t('org.plan.rules')} {t('billing.rules')}</span></div>
      </div>

      <h2 className="sub-heading">{t('billing.invoices')}</h2>
      <div className="table-card soft-card" data-testid="invoices">
        <table>
          <thead><tr><th>{t('billing.number')}</th><th>{t('billing.period')}</th><th>{t('billing.amountLabel')}</th><th>{t('billing.due')}</th><th>{t('org.team.status')}</th></tr></thead>
          <tbody>
            {b.invoices.length ? b.invoices.map(i => (
              <tr key={i.id}>
                <td>{i.number}<small className="cell-sub">{t(`billing.kind.${i.kind}` as TKey)} · {planName(t, i.plan)}</small></td>
                <td>{formatDay(i.periodStart)} → {formatDay(i.periodEnd)}</td>
                <td>{money(i.amountMinor)}</td>
                <td>{formatDay(i.dueDate)}</td>
                <td><Pill tone={INVOICE_TONE[i.status]}>{t(`billing.invoice.${i.status}` as TKey)}</Pill></td>
              </tr>
            )) : <tr><td colSpan={5} className="muted">{t('billing.noInvoice')}</td></tr>}
          </tbody>
        </table>
      </div>

      <h2 className="sub-heading">{t('org.plan.change')}</h2>
      {!b.canChangePlan && <p className="safe-note">{t('error.PLAN_CHANGE_BLOCKED')}</p>}
      {done && <p className="inline-confirm" role="status">{t(done.effective === 'NOW' ? 'org.plan.changedNow' : 'org.plan.changedLater', { plan: planName(t, done.plan), date: formatDay(done.date) })}</p>}
      <div className="pricing-row compact-plans">
        {plans.map(p => (
          <article key={p.code} className={`plan-card ${p.code === b.plan ? 'plan-featured' : ''}`}>
            <h3>{planName(t, p.code)}</h3>
            <p>{t(`plan.${p.code}.tagline` as TKey)}</p>
            {p.code === b.plan
              ? <Pill>{t('org.plan.yourPlan')}</Pill>
              : <button className="btn-light" disabled={!b.canChangePlan} onClick={() => ask(p.code)} data-testid={`plan-change-${p.code}`}>{t(p.rank > plan.rank ? 'org.plan.upgrade' : 'org.plan.downgrade')}</button>}
          </article>
        ))}
      </div>

      <DataAndSupport />

      {(b.status === 'ACTIVE' || b.status === 'PAST_DUE') && (
        <section className="settings-card soft-card" data-testid="cancellation">
          <div className="setting-row">
            <span><b>{t(b.cancelAtPeriodEnd ? 'billing.cancelScheduled' : 'billing.cancelTitle')}</b>
              <small>{b.cancelAtPeriodEnd && b.dueDate ? t('billing.cancelScheduledText', { date: formatDay(b.dueDate) }) : t('billing.cancelText')}</small></span>
            {b.cancelAtPeriodEnd
              ? <button className="btn-light" onClick={() => cancellation(false)} data-testid="cancel-withdraw">{t('billing.cancelWithdraw')}</button>
              : <button className="outline-action" onClick={() => setConfirmCancel(true)} data-testid="cancel-schedule">{t('billing.cancelButton')}</button>}
          </div>
        </section>
      )}

      {preview && (
        <ConfirmDialog
          title={t('billing.previewTitle', { plan: planName(t, preview.plan) })}
          message={preview.effective === 'NOW'
            ? t('billing.previewNow', { amount: money(preview.amountMinor ?? null) })
            : t('billing.previewLater', { date: formatDay(preview.date) })}
          confirm={t('common.confirm')}
          onClose={() => setPreview(null)}
          onConfirm={change}
        />
      )}
      {confirmCancel && b.dueDate && (
        <ConfirmDialog title={t('billing.cancelTitle')} message={t('billing.cancelConfirm', { date: formatDay(b.dueDate) })}
          confirm={t('billing.cancelButton')} onClose={() => setConfirmCancel(false)} onConfirm={() => cancellation(true)} />
      )}
    </>
  );
}

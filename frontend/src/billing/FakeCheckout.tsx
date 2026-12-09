/**
 * The FAKE payment provider's "hosted checkout" page (only reachable when the platform runs the
 * fake provider, i.e. no Stripe keys). It says SIMULATED. Confirming asks the platform to produce
 * the signed event Stripe would send; the organization changes only through that event.
 * The return addresses come from the platform; only same-origin ones are followed.
 */
import { useState } from 'react';
import { useLocation, useSearch } from 'wouter';
import { Lock } from 'lucide-react';
import { api } from '../api';
import { useT } from '../i18n';
import { Brand, ErrorNote, Pill } from '../shared/ui';

/** A return address of this app only (path and query), never another site. */
export function sameOriginPath(url: string | null, fallback: string): string {
  if (!url) return fallback;
  try {
    const target = new URL(url, window.location.origin);
    return target.origin === window.location.origin ? target.pathname + target.search : fallback;
  } catch {
    return fallback;
  }
}

export function FakeCheckout() {
  const t = useT();
  const [, navigate] = useLocation();
  const params = new URLSearchParams(useSearch());
  const session = params.get('session') ?? '';
  const next = sameOriginPath(params.get('next'), '/');
  const back = sameOriginPath(params.get('back'), '/');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const pay = () => {
    setBusy(true); setError(null);
    api.completeFakePayment(session).then(() => navigate(next)).catch(e => { setError(e); setBusy(false); });
  };
  return (
    <main className="signup-page landing-bg">
      <header className="landing-nav pill-nav"><Brand /></header>
      <section className="signup-body">
        <div className="stripe-box fake-checkout" data-testid="fake-checkout">
          <div className="stripe-top"><span className="stripe-word">{t('billing.fake.title')}</span><Pill tone="amber">{t('signup.simulated')}</Pill></div>
          <p className="stripe-note"><Lock size={13} /> {t('billing.fake.text')}</p>
          <ErrorNote error={error} />
          <button className="stripe-pay" disabled={busy || !session} onClick={pay} data-testid="fake-pay">{busy ? t('common.wait') : t('billing.fake.pay')}</button>
          <button className="btn-light" onClick={() => navigate(back)}>{t('common.cancel')}</button>
        </div>
      </section>
    </main>
  );
}

/**
 * Signup, on the real backend (platform-service through the api-gateway):
 *   type and plan -> admin account (organization PENDING_PAYMENT + first ORG_ADMIN in Keycloak)
 *   -> e-mail check (link with a one-time token) -> payment -> activation -> first sign-in
 *   -> onboarding wizard (first site, first queue, optional colleague).
 * Two parts are SIMULATED on the server, and the screens say so: the e-mail (it lands in an
 * outbox this tab can read) and the payment (no payment provider is connected yet).
 */
import { useEffect, useState, type ReactNode } from 'react';
import { Link, useLocation, useSearch } from 'wouter';
import { ArrowLeft, ArrowRight, Building2, Check, Inbox, Landmark, LoaderCircle, Lock, LogIn, MailCheck, Stethoscope, type LucideIcon } from 'lucide-react';
import { ORG_TYPES, PLAN_CODES, api, type OrgType, type PlanCode, type SignupDraft } from '../api';
import { accessToken, login } from '../auth';
import { serverChanged } from '../http';
import { VocabularyProvider, formatDay, translate, useT, type TKey } from '../i18n';
import { PlanCard } from '../landing/Landing';
import { useApi } from '../shared/use-api';
import { Brand, ErrorNote, Pill, planName } from '../shared/ui';

const STEPS = ['type', 'plan', 'account', 'verify', 'payment', 'activating', 'onboarding'] as const;
type Step = (typeof STEPS)[number];
const TYPE_ICONS: Record<OrgType, LucideIcon> = { clinic: Stethoscope, agency: Building2, counter: Landmark };

/** The first step the draft still needs: a later step cannot be opened before. */
function firstOpenStep(d: SignupDraft): Step {
  if (!d.type) return 'type';
  if (!d.plan) return 'plan';
  if (!d.orgId) return 'account';
  if (!d.emailVerified) return 'verify';
  if (d.status === 'PENDING_PAYMENT') return 'payment';
  return 'onboarding';
}

export function Signup({ step }: { step: string }) {
  const search = useSearch();
  const token = new URLSearchParams(search).get('token');
  // the link of the verification e-mail: /signup/verify?token=...
  if (step === 'verify' && token) return <VerifyLink token={token} />;
  return <SignupSteps step={step} />;
}

function SignupSteps({ step }: { step: string }) {
  const draft = useApi(() => api.signup(), []);
  if (draft.error) return <SignupShell step="type"><ErrorNote error={draft.error} /></SignupShell>;
  if (!draft.data) return null;
  const d = draft.data;
  const wanted = (STEPS as readonly string[]).includes(step) ? (step as Step) : 'type';
  const limit = firstOpenStep(d);
  // payment and activation can be revisited; nothing after the first missing piece can be opened
  const allowed = STEPS.indexOf(wanted) <= STEPS.indexOf(limit) || (wanted === 'activating' && d.emailVerified);
  const current: Step = allowed ? wanted : limit;
  return (
    <VocabularyProvider type={d.type ?? 'agency'}>
      <SignupShell step={current}>
        {current === 'type' && <TypeStep draft={d} />}
        {current === 'plan' && <PlanStep draft={d} />}
        {current === 'account' && <AccountStep draft={d} />}
        {current === 'verify' && <VerifyStep draft={d} />}
        {current === 'payment' && <PaymentStep />}
        {current === 'activating' && <ActivatingStep draft={d} />}
        {current === 'onboarding' && <OnboardingStep />}
      </SignupShell>
    </VocabularyProvider>
  );
}

function SignupShell({ step, children }: { step: Step; children: ReactNode }) {
  const t = useT();
  const index = STEPS.indexOf(step);
  return (
    <main className="signup-page landing-bg">
      <header className="landing-nav pill-nav"><Brand /><Link href="/" className="btn-light"><ArrowLeft size={15} /> {t('common.home')}</Link></header>
      <ol className="signup-stepper" aria-label={t('signup.stepsLabel')}>
        {STEPS.map((s, i) => (
          <li key={s} className={`${i === index ? 'active' : ''} ${i < index ? 'done' : ''}`} aria-current={i === index ? 'step' : undefined}>
            <span>{i < index ? <Check size={12} /> : i + 1}</span>{t(`signup.step.${s}` as TKey)}
          </li>
        ))}
      </ol>
      <section className="signup-body">{children}</section>
    </main>
  );
}

function StepHead({ step, title, text }: { step: Step; title: string; text?: string }) {
  const t = useT();
  return <div className="signup-head"><div className="label">{t('signup.stepOf', { n: STEPS.indexOf(step) + 1, total: STEPS.length })}</div><h1>{title}</h1>{text && <p className="muted">{text}</p>}</div>;
}

// ---------------------------------------------------------------- 1. type

function TypeStep({ draft }: { draft: SignupDraft }) {
  const t = useT();
  const [, navigate] = useLocation();
  const search = useSearch();
  const fromLanding = new URLSearchParams(search).get('plan');
  const presetPlan = PLAN_CODES.find(code => code === fromLanding) ?? draft.plan;
  const [busy, setBusy] = useState(false);
  const choose = (type: OrgType) => { setBusy(true); api.signupChoose(type, presetPlan).then(() => navigate('/signup/plan')).finally(() => setBusy(false)); };
  return (
    <>
      <StepHead step="type" title={t('signup.type.title')} text={t('signup.type.text')} />
      <div className="type-grid">
        {ORG_TYPES.map(type => {
          const Icon = TYPE_ICONS[type];
          return (
            <button key={type} type="button" className={`type-card choice ${draft.type === type ? 'selected' : ''}`} disabled={busy} onClick={() => choose(type)} data-testid={`signup-type-${type}`}>
              <span className="type-icon"><Icon size={22} /></span>
              <h3>{translate(type, 'landing.types.name')}</h3>
              <p>{translate(type, 'landing.types.hint')}</p>
              <div className="type-words">{translate(type, 'landing.types.words')}</div>
            </button>
          );
        })}
      </div>
      <p className="muted small-print">{t('signup.type.note')}</p>
    </>
  );
}

// ---------------------------------------------------------------- 2. plan

function PlanStep({ draft }: { draft: SignupDraft }) {
  const t = useT();
  const [, navigate] = useLocation();
  const plans = useApi(() => api.plans(), []);
  const select = (plan: PlanCode) => { void api.signupChoose(draft.type!, plan); };
  return (
    <>
      <StepHead step="plan" title={t('signup.plan.title')} text={t('signup.plan.text')} />
      <div className="pricing-row">
        {(plans.data ?? []).map(plan => <PlanCard key={plan.code} plan={plan} all={plans.data ?? []} selected={draft.plan === plan.code} onSelect={() => select(plan.code)} />)}
      </div>
      <p className="muted small-print">{t('plan.provisional')} {t('signup.plan.rules')}</p>
      <div className="signup-actions">
        <Link href="/signup/type" className="btn-light"><ArrowLeft size={15} /> {t('common.back')}</Link>
        <button className="btn-dark" disabled={!draft.plan} onClick={() => navigate('/signup/account')} data-testid="signup-next">{t('common.next')} <ArrowRight size={15} /></button>
      </div>
    </>
  );
}

// ---------------------------------------------------------------- 3. admin account

function AccountStep({ draft }: { draft: SignupDraft }) {
  const t = useT();
  const [, navigate] = useLocation();
  const [error, setError] = useState<unknown>(null);
  const [mismatch, setMismatch] = useState(false);
  const [busy, setBusy] = useState(false);
  const submit = (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const data = new FormData(e.currentTarget);
    if (data.get('password') !== data.get('password2')) { setMismatch(true); return; }
    setMismatch(false); setBusy(true); setError(null);
    // the password goes to the identity provider (Keycloak) through the platform, and is stored nowhere else
    api.signupAccount(String(data.get('orgName') ?? ''), String(data.get('adminName') ?? ''), String(data.get('email') ?? ''), String(data.get('password') ?? ''))
      .then(() => navigate('/signup/verify')).catch(setError).finally(() => setBusy(false));
  };
  return (
    <>
      <StepHead step="account" title={t('signup.account.title')} text={t('signup.account.text', { plan: draft.plan ? planName(t, draft.plan) : '' })} />
      <form className="soft-card signup-form" onSubmit={submit}>
        <label>{t('signup.account.orgName')}<input name="orgName" required maxLength={120} defaultValue={draft.orgName} placeholder={t('signup.account.orgNamePlaceholder')} /></label>
        <label>{t('signup.account.adminName')}<input name="adminName" required maxLength={120} defaultValue={draft.adminName} autoComplete="name" /></label>
        <label>{t('signup.account.email')}<input name="email" type="email" required defaultValue={draft.email} autoComplete="email" /></label>
        <label>{t('signup.account.password')}<input name="password" type="password" required minLength={8} maxLength={128} autoComplete="new-password" /></label>
        <label>{t('signup.account.password2')}<input name="password2" type="password" required minLength={8} maxLength={128} autoComplete="new-password" /></label>
        {mismatch && <p className="safe-note" role="alert">{t('signup.account.mismatch')}</p>}
        <ErrorNote error={error} />
        <div className="signup-actions">
          <Link href="/signup/plan" className="btn-light"><ArrowLeft size={15} /> {t('common.back')}</Link>
          <button type="submit" className="btn-dark" disabled={busy} data-testid="signup-create">{busy ? t('common.wait') : t('signup.account.submit')} <ArrowRight size={15} /></button>
        </div>
      </form>
    </>
  );
}

// ---------------------------------------------------------------- 4. e-mail check

/** SIMULATED e-mail: the platform keeps the message in an outbox; this tab shows it. */
function VerifyStep({ draft }: { draft: SignupDraft }) {
  const t = useT();
  const emails = useApi(() => api.signupEmails(), []);
  const link = (body: string) => body.match(/https?:\/\/\S+\/signup\/verify\?token=[A-Za-z0-9_-]+/)?.[0] ?? null;
  return (
    <div className="soft-card signup-center">
      <span className="signup-icon"><MailCheck size={26} /></span>
      <StepHead step="verify" title={t('signup.verify.title')} text={t('signup.verify.text', { email: draft.email })} />
      <p className="muted">{t('signup.verify.why')}</p>
      <section className="simulated-inbox" aria-label={t('signup.verify.inbox')} data-testid="simulated-inbox">
        <div className="label"><Inbox size={14} /> {t('signup.verify.inbox')} <Pill tone="gray">{t('signup.simulated')}</Pill></div>
        <ErrorNote error={emails.error} />
        {(emails.data ?? []).map((m, i) => {
          const url = link(m.body);
          const path = url ? new URL(url).pathname + new URL(url).search : null;
          return (
            <article key={i} className="inbox-message">
              <b>{m.subject}</b><small>{m.recipient}</small>
              {path && <Link href={path} className="btn-dark" data-testid="signup-verify">{t('signup.verify.open')} <ArrowRight size={15} /></Link>}
            </article>
          );
        })}
        <p className="muted small-print">{t('signup.verify.simulatedNote')}</p>
      </section>
    </div>
  );
}

/** The link of the verification e-mail. Uses its token once, then continues with the payment. */
function VerifyLink({ token }: { token: string }) {
  const t = useT();
  const [, navigate] = useLocation();
  const [state, setState] = useState<'busy' | 'done' | unknown>('busy');
  useEffect(() => { api.signupVerify(token).then(() => setState('done'), setState); }, [token]);
  return (
    <SignupShell step="verify">
      <div className="soft-card signup-center" data-testid="verify-link">
        <span className={`signup-icon ${state === 'done' ? 'ok' : ''}`}>{state === 'busy' ? <LoaderCircle size={26} className="spin" /> : state === 'done' ? <Check size={26} /> : <MailCheck size={26} />}</span>
        <StepHead step="verify" title={t(state === 'done' ? 'signup.verify.done' : state === 'busy' ? 'common.wait' : 'signup.verify.failed')} />
        {state !== 'busy' && state !== 'done' && <ErrorNote error={state} />}
        {state === 'done' && <button className="btn-dark" onClick={() => navigate('/signup/payment')} data-testid="signup-to-payment">{t('signup.verify.continue')} <ArrowRight size={15} /></button>}
      </div>
    </SignupShell>
  );
}

// ---------------------------------------------------------------- 5. payment (SIMULATED)

function PaymentStep() {
  const t = useT();
  const checkout = useApi(() => api.checkout(), []);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const c = checkout.data;
  // the browser leaves for the provider's page; it comes back to /signup/activating
  const pay = () => { setBusy(true); setError(null); api.pay().catch(e => { setError(e); setBusy(false); }); };
  if (!c) return <ErrorNote error={checkout.error} />;
  return (
    <>
      <StepHead step="payment" title={t('signup.payment.title')} text={t('signup.payment.text')} />
      <div className="checkout-grid">
        <section className="soft-card checkout-summary">
          <div className="label">{t('signup.payment.summary')}</div>
          <h2>{planName(t, c.plan)}</h2>
          <div className="checkout-line"><span>{t('signup.payment.firstPeriod')}</span><b>{formatDay(c.periodStart)} → {formatDay(c.periodEnd)}</b></div>
          <div className="checkout-line"><span>{t('signup.payment.prorata')}</span><b>{t('signup.payment.days', { days: c.days, total: c.daysInMonth })}</b></div>
          <div className="checkout-line"><span>{t('signup.payment.amount')}</span><b>{c.monthlyPrice === null ? t('plan.priceTbc') : t('signup.payment.amountValue', { amount: Math.round(c.monthlyPrice * c.days / c.daysInMonth) })}</b></div>
          <div className="checkout-line"><span>{t('signup.payment.next')}</span><b>{formatDay(c.nextFullPayment)}</b></div>
          <p className="muted small-print">{t('signup.payment.rule')}</p>
        </section>
        <section className="stripe-box" aria-label={t('signup.payment.box')} data-testid="simulated-payment">
          <div className="stripe-top"><span className="stripe-word">{t('signup.payment.box')}</span></div>
          <p className="stripe-note"><Lock size={13} /> {t('signup.payment.noRealCard')}</p>
          <ErrorNote error={error} />
          <button className="stripe-pay" disabled={busy} onClick={pay} data-testid="signup-pay">{busy ? t('common.wait') : t('signup.payment.pay')}</button>
        </section>
      </div>
    </>
  );
}

// ---------------------------------------------------------------- 6. activation

function ActivatingStep({ draft }: { draft: SignupDraft }) {
  const t = useT();
  const active = draft.status === 'ACTIVE';
  // the provider's signed event may take a few seconds: ask again until it has arrived
  useEffect(() => {
    if (active) return;
    const timer = setInterval(() => serverChanged(), 3000);
    return () => clearInterval(timer);
  }, [active]);
  return (
    <div className="soft-card signup-center" data-testid="signup-activating">
      <span className={`signup-icon ${active ? 'ok' : ''}`}>{active ? <Check size={26} /> : <LoaderCircle size={26} className="spin" />}</span>
      <StepHead step="activating" title={t(active ? 'signup.activating.done' : 'signup.activating.title')} text={t(active ? 'signup.activating.signIn' : 'signup.activating.text')} />
      {active && <button className="btn-dark" onClick={() => login('/signup/onboarding')} data-testid="signup-sign-in"><LogIn size={15} /> {t('signup.activating.signInButton')}</button>}
    </div>
  );
}

// ---------------------------------------------------------------- 7. onboarding wizard (signed in)

function OnboardingStep() {
  const t = useT();
  const signedIn = useApi(() => accessToken().then(token => token !== null), []);
  const profile = useApi(() => (signedIn.data ? api.workspace() : Promise.resolve(null)), [signedIn.data]);
  const progress = useApi(() => (signedIn.data ? api.workspaceProgress() : Promise.resolve(null)), [signedIn.data]);
  const [part, setPart] = useState(0);
  const [values, setValues] = useState({ siteName: '', city: '', address: '', queueName: '', prefix: 'A', inviteEmail: '' });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [done, setDone] = useState<{ invited: { email: string; temporaryPassword: string } | null } | null>(null);
  const field = (name: keyof typeof values) => ({ name, value: values[name] || (name === 'siteName' ? profile.data?.name ?? '' : ''), onChange: (e: React.ChangeEvent<HTMLInputElement>) => setValues(v => ({ ...v, [name]: e.target.value })) });

  if (signedIn.data === undefined) return <p className="muted">{t('common.loading')}</p>;
  if (!signedIn.data) {
    return (
      <div className="soft-card signup-center">
        <StepHead step="onboarding" title={t('signup.onboarding.title')} text={t('signup.activating.signIn')} />
        <button className="btn-dark" onClick={() => login('/signup/onboarding')} data-testid="signup-sign-in"><LogIn size={15} /> {t('signup.activating.signInButton')}</button>
      </div>
    );
  }
  if (done) {
    return (
      <div className="soft-card signup-center" data-testid="signup-done">
        <span className="signup-icon ok"><Check size={26} /></span>
        <StepHead step="onboarding" title={t('signup.onboarding.doneTitle')} text={t('signup.onboarding.doneText')} />
        {done.invited && <p className="status-banner amber" data-testid="invited">{t('org.team.invited', { email: done.invited.email })} <b className="temporary-password">{done.invited.temporaryPassword}</b></p>}
        <Link href="/app/dashboard" className="btn-dark" data-testid="signup-open-space">{t('signup.onboarding.open')} <ArrowRight size={15} /></Link>
      </div>
    );
  }
  if (profile.error || progress.error) return <ErrorNote error={profile.error ?? progress.error} />;
  if (!profile.data || !progress.data) return <p className="muted">{t('common.loading')}</p>;
  if (progress.data.step === 3 && !busy) {
    return <div className="soft-card signup-center">
      <StepHead step="onboarding" title={t('signup.onboarding.already')} />
      <Link href="/app/dashboard" className="btn-dark">{t('signup.onboarding.open')} <ArrowRight size={15} /></Link>
    </div>;
  }
  const currentPart = Math.min(2, Math.max(part, progress.data.step));
  const next = (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    if (currentPart < 2) { setPart(currentPart + 1); return; }
    setBusy(true); setError(null);
    api.onboarding({ ...values, siteName: values.siteName || profile.data?.name || "" }).then(setDone).catch(setError).finally(() => setBusy(false));
  };
  const parts: TKey[] = ['signup.onboarding.part1', 'signup.onboarding.part2', 'signup.onboarding.part3'];
  return (
    <>
      <StepHead step="onboarding" title={t('signup.onboarding.title')} text={t('signup.onboarding.text')} />
      <div className="wizard-tabs">{parts.map((key, i) => <span key={key} className={i === currentPart ? 'active' : i < currentPart ? 'done' : ''}>{i + 1}. {t(key)}</span>)}</div>
      <form className="soft-card signup-form" onSubmit={next}>
        {currentPart === 0 && <>
          <label>{t('signup.onboarding.siteName')}<input required maxLength={120} {...field('siteName')} /></label>
          <label>{t('org.sites.city')}<input required maxLength={80} {...field('city')} /></label>
          <label>{t('org.sites.address')}<input required maxLength={200} {...field('address')} /></label>
        </>}
        {currentPart === 1 && <>
          <label>{t('signup.onboarding.queueName')}<input required maxLength={80} placeholder={t('signup.onboarding.queuePlaceholder')} {...field('queueName')} /></label>
          <label>{t('org.queues.prefix')}<input required pattern="[A-Za-z0-9]{1,4}" {...field('prefix')} /></label>
        </>}
        {currentPart === 2 && <>
          <label>{t('signup.onboarding.invite')}<input type="email" placeholder={t('signup.onboarding.invitePlaceholder')} {...field('inviteEmail')} /></label>
          <p className="muted small-print">{t('signup.onboarding.inviteHint')}</p>
        </>}
        <ErrorNote error={error} />
        <div className="signup-actions">
          {currentPart > (progress.data?.step ?? 0) ? <button type="button" className="btn-light" onClick={() => setPart(currentPart - 1)}><ArrowLeft size={15} /> {t('common.back')}</button> : <span />}
          <button type="submit" className="btn-dark" disabled={busy} data-testid="onboarding-next">{currentPart < 2 ? t('common.next') : busy ? t('common.wait') : t('signup.onboarding.finish')} <ArrowRight size={15} /></button>
        </div>
      </form>
    </>
  );
}

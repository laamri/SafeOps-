/**
 * B2B showcase: what Tiko does for an organization, for which types, and the plans.
 * Plans come from the api (plan table), never from this file.
 */
import { Link } from 'wouter';
import { ArrowDown, ArrowRight, Bell, Building2, Check, Clock3, Landmark, QrCode, Stethoscope, Users, type LucideIcon } from 'lucide-react';
import { OPTIONAL_MODULES, ORG_TYPES, api, type OrgType, type Plan } from '../api';
import { VocabularyProvider, translate, useT, type TKey } from '../i18n';
import { useApi } from '../shared/use-api';
import { Brand, LockedBadge, lowestPlanWith, planName } from '../shared/ui';

const TYPE_ICONS: Record<OrgType, LucideIcon> = { clinic: Stethoscope, agency: Building2, counter: Landmark };

export function Landing() {
  // the showcase speaks of "clients"; each type card below uses its own words
  return <VocabularyProvider type="agency"><LandingContent /></VocabularyProvider>;
}

function LandingContent() {
  const t = useT();
  const plans = useApi(() => api.plans(), []);
  return (
    <main className="landing-bg">
      <div className="landing-nav pill-nav">
        <Brand />
        <nav className="landing-nav-links">
          <a href="#fonctionnalites">{t('landing.nav.features')}</a>
          <a href="#pour-qui">{t('landing.nav.organizations')}</a>
          <a href="#offres">{t('landing.nav.plans')}</a>
        </nav>
        <div className="landing-actions">
          <Link href="/citizen" className="nav-login">{t('customer.citizen.title')}</Link>
          <Link href="/login" className="nav-login">{t('landing.nav.login')}</Link>
          <Link href="/signup" className="btn-dark nav-cta">{t('landing.nav.signup')} <ArrowRight size={15} /></Link>
        </div>
      </div>

      <section className="hero wide-shell mesh-hero">
        <div className="hero-layout">
          <div className="hero-copy fade-up">
            <div className="eyebrow"><span className="eyebrow-pip" /> {t('landing.hero.eyebrow')}</div>
            <h1 className="hero-heading">{t('landing.hero.title1')}<br /><em>{t('landing.hero.title2')}</em></h1>
            <p className="hero-lead">{t('landing.hero.lead')}</p>
            <div className="hero-buttons">
              <Link href="/signup" className="btn-dark">{t('landing.hero.cta')} <ArrowRight size={17} /></Link>
              <a href="#offres" className="btn-light">{t('landing.hero.secondary')}</a>
            </div>
          </div>
          <div className="phone-wrap fade-up">
            <div className="orb orb-one" /><div className="orb orb-two" />
            <div className="phone-float float-position glass"><div className="mini-icon mint"><QrCode size={16} /></div><div><small>{t('landing.phone.scan')}</small><b>{t('landing.phone.scanValue')}</b></div></div>
            <div className="phone-shell"><div className="phone-notch" /><div className="phone-screen">
              <div className="phone-top"><Brand /><Bell size={17} /></div>
              <div className="ticket-preview"><div className="ticket-top"><span>{t('landing.phone.ticket')}</span><span className="live-dot" /></div><strong>A-012</strong><div className="ticket-divider" /><div className="ticket-facts"><span>{t('landing.phone.position')}<b>{t('landing.phone.positionValue')}</b></span></div></div>
            </div></div>
            <div className="phone-float float-time glass"><div className="time-icon"><Clock3 size={17} /></div><div><small>{t('landing.phone.estimate')}</small><b>{t('landing.phone.estimateValue')}</b></div></div>
          </div>
        </div>
        <div className="hero-note"><span>{t('landing.hero.note')}</span><ArrowDown size={15} /></div>
      </section>

      <section className="steps-section wide-shell" id="fonctionnalites">
        <div className="section-intro"><div className="label">{t('landing.steps.eyebrow')}</div><h2>{t('landing.steps.title')}</h2><p>{t('landing.steps.lead')}</p></div>
        <div className="steps-row">
          {([1, 2, 3] as const).map((n, i) => (
            <article className="step-card" key={n}><div className="step-card-top"><span>0{n}</span></div><h3>{t(`landing.steps.${n}.title`)}</h3><p>{t(`landing.steps.${n}.text`)}</p><div className={`step-line step-${i}`} /></article>
          ))}
        </div>
      </section>

      <section id="pour-qui" className="establishment-band">
        <div className="wide-shell">
          <div className="section-intro"><div className="label">{t('landing.types.eyebrow')}</div><h2>{t('landing.types.title')}</h2><p>{t('landing.types.lead')}</p></div>
          <div className="type-grid">
            {ORG_TYPES.map(type => {
              const Icon = TYPE_ICONS[type];
              const w = (key: TKey) => translate(type, key);
              return (
                <article className="type-card" key={type}>
                  <span className="type-icon"><Icon size={22} /></span>
                  <h3>{w('landing.types.name')}</h3>
                  <p>{w('landing.types.hint')}</p>
                  <div className="type-words">{w('landing.types.words')}</div>
                </article>
              );
            })}
          </div>
        </div>
      </section>

      <section id="offres" className="pricing-section wide-shell">
        <div className="pricing-head">
          <div><div className="label">{t('landing.plans.eyebrow')}</div><h2>{t('landing.plans.title')}</h2></div>
          <p>{t('landing.plans.lead')}</p>
        </div>
        <div className="pricing-row">
          {(plans.data ?? []).map((plan, i) => <PlanCard key={plan.code} plan={plan} all={plans.data ?? []} featured={i === 1} />)}
        </div>
        <p className="muted small-print plans-note">{t('plan.provisional')} {t('landing.plans.billing')}</p>
      </section>

      <section className="cta-band wide-shell">
        <div className="cta-inner">
          <div><div className="label">{t('landing.cta.eyebrow')}</div><h2>{t('landing.cta.title')}</h2><p>{t('landing.cta.text')}</p></div>
          <div className="cta-actions"><Link href="/signup" className="btn-dark">{t('landing.nav.signup')} <ArrowRight size={16} /></Link></div>
        </div>
      </section>

      <footer className="landing-footer wide-shell">
        <Brand />
        <span>{t('landing.footer')}</span>
        <div><a href="#fonctionnalites">{t('landing.nav.features')}</a><a href="#offres">{t('landing.nav.plans')}</a><Link href="/login">{t('landing.nav.login')}</Link></div>
      </footer>
    </main>
  );
}

/** One plan of the plan table. Also used by the signup flow. */
export function PlanCard({ plan, all, featured = false, selected = false, onSelect }: { plan: Plan; all: Plan[]; featured?: boolean; selected?: boolean; onSelect?: () => void }) {
  const t = useT();
  // modules of the other plans that this one lacks, plus SMS which no plan has yet
  const missing = OPTIONAL_MODULES.filter(m => !plan.modules.includes(m));
  const lower = all.filter(p => p.rank < plan.rank).sort((a, b) => b.rank - a.rank)[0];
  const extra = plan.modules.filter(m => !lower?.modules.includes(m));
  return (
    <article className={`plan-card ${featured ? 'plan-featured' : ''} ${selected ? 'plan-selected' : ''}`} data-testid={`plan-${plan.code}`}>
      <h3>{planName(t, plan.code)}</h3>
      <p>{t(`plan.${plan.code}.tagline` as TKey)}</p>
      <div className="price">{plan.monthlyPrice === null ? t('plan.priceTbc') : t('plan.pricePerMonth', { price: plan.monthlyPrice })}</div>
      <div className="plan-rule" />
      <div className="plan-feature"><Check size={15} /> {plan.maxSites === null ? t('plan.unlimitedSites') : plan.maxSites === 1 ? t('plan.limitSites', { n: 1 }) : t('plan.limitSitesMany', { n: plan.maxSites })}</div>
      <div className="plan-feature"><Users size={15} /> {plan.maxStaff === null ? t('plan.unlimitedStaff') : t('plan.limitStaff', { n: plan.maxStaff })}</div>
      <div className="plan-feature"><Check size={15} /> {t('plan.base')}</div>
      {lower && extra.length > 0 && <div className="plan-feature plan-plus">{t('landing.plans.plus', { plan: planName(t, lower.code) })}</div>}
      {extra.map(m => <div className="plan-feature" key={m}><Check size={15} /> {t(`module.${m}` as TKey)}</div>)}
      {missing.map(m => <div className="plan-feature plan-missing" key={m}><span>{t(`module.${m}` as TKey)}</span><LockedBadge plan={lowestPlanWith(m, all)} /></div>)}
      {onSelect
        ? <button type="button" className={selected ? 'btn-dark' : 'btn-light'} onClick={onSelect}>{selected ? t('signup.plan.chosen') : t('signup.plan.choose')}</button>
        : <Link href={`/signup?plan=${plan.code}`} className={featured ? 'btn-dark' : 'btn-light'}>{t('landing.plans.cta', { plan: planName(t, plan.code) })} <ArrowRight size={15} /></Link>}
    </article>
  );
}

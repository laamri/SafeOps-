/**
 * Public pages for customers, on the real backend. No account and no login: they are reached by
 * the QR code of a queue (/q/:code) or by a link (/t/:token for a ticket, /rdv/:token for an
 * appointment). The page only sends the code or token it was given; the organization and the site
 * are found by the server. When the organization cannot take customers, every page shows the same
 * neutral message, whatever the reason.
 */
import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { Link, useLocation } from 'wouter';
import { ArrowRight, CalendarDays, Check, CheckCircle2, Clock3, MapPin, ShieldCheck, Ticket as TicketIcon, Users } from 'lucide-react';
import { ApiError, api, type OrgType, type PublicTicket, type Slot } from '../api';
import { serverChanged } from '../http';
import { VocabularyProvider, errorText, formatDate, formatShortDay, formatTime, useT } from '../i18n';
import { useApi } from '../shared/use-api';
import { Brand, ConfirmDialog, ErrorNote, Pill } from '../shared/ui';

/** How often a ticket page asks for its position (the agent's call shows within this delay). */
const TICKET_REFRESH_MS = 5000;

function CustomerShell({ children }: { children: ReactNode }) {
  const t = useT();
  return (
    <div className="client-app">
      <header className="client-top"><Brand /></header>
      <main className="client-main customer-main">{children}</main>
      <footer className="customer-foot">{t('customer.footer')}</footer>
    </div>
  );
}

/** Same neutral page whatever the reason (suspended, not paid, closed account, unreachable). */
function Unavailable() {
  const t = useT();
  return <CustomerShell><div className="empty-state" data-testid="service-unavailable"><div className="empty-icon"><Clock3 size={24} /></div><h1>{t('customer.unavailable.title')}</h1><p className="muted">{t('customer.unavailable.text')}</p></div></CustomerShell>;
}

/** Loading, or why nothing can be shown: an unknown code or link, or the neutral message. */
function Loading({ error }: { error: unknown }) {
  const t = useT();
  if (error instanceof ApiError && error.code === 'UNAVAILABLE') return <Unavailable />;
  if (error instanceof ApiError && error.code === 'NOT_FOUND') {
    return <CustomerShell><div className="empty-state" data-testid="not-found"><div className="empty-icon"><TicketIcon size={24} /></div><h1>{t('customer.notFound.title')}</h1><p className="muted">{t('customer.notFound.text')}</p></div></CustomerShell>;
  }
  return <CustomerShell><div className="empty-state"><p className="muted">{error ? errorText(t, error) : t('common.loading')}</p></div></CustomerShell>;
}

function WithVocabulary({ type, children }: { type: OrgType | null | undefined; children: ReactNode }) {
  return <VocabularyProvider type={type ?? 'clinic'}>{children}</VocabularyProvider>;
}

// ---------------------------------------------------------------- queue page (from the QR code)

export function PublicQueuePage({ code }: { code: string }) {
  const t = useT();
  const [, navigate] = useLocation();
  const queue = useApi(() => api.publicQueue(code), [code]);
  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const q = queue.data;
  if (!q) return <Loading error={queue.error} />;
  if (q.state === 'UNAVAILABLE') return <Unavailable />;
  const open = q.state === 'OPEN';
  const take = () => {
    setBusy(true); setError(null);
    api.takeTicket(code, name, email).then(ticket => navigate(`/t/${ticket.token}`)).catch(e => { setError(e); setBusy(false); });
  };
  return (
    <WithVocabulary type={q.orgType}>
      <CustomerShell>
        <div className="detail-hero soft-card" data-testid="public-queue">
          <div className="detail-org-top">
            <span className="org-mark large" style={{ background: q.tint, color: q.color }}>{q.shortName}</span>
            <div><Pill tone={open ? 'green' : 'amber'}>{open ? t('customer.queue.openHours', { from: q.opensAt, to: q.closesAt }) : t('customer.queue.closed')}</Pill><h1>{q.siteName}</h1><p>{q.queueName}</p></div>
          </div>
          <div className="detail-address"><MapPin size={15} />{q.address}, {q.city}</div>
          <div className="detail-queue-stats">
            <div><small>{t('customer.queue.waiting')}</small><b data-testid="waiting">{t('customer.queue.people', { n: q.waiting })}</b></div>
            <div><small>{t('customer.queue.estimate')}</small><b>{t('common.minutes', { n: q.estimatedWaitMinutes })}</b></div>
          </div>
        </div>
        <div className="detail-columns">
          <section className="soft-card queue-picker">
            <div className="label">{t('customer.queue.joinEyebrow')}</div>
            <h2>{t('customer.queue.joinTitle')}</h2>
            <label className="appointment-field">{t('customer.queue.nameLabel')}<input value={name} maxLength={40} onChange={e => setName(e.target.value)} placeholder={t('customer.queue.namePlaceholder')} data-testid="ticket-name" /></label>
            <label className="appointment-field">{t('customer.queue.emailLabel')}<input type="email" value={email} maxLength={254} onChange={e => setEmail(e.target.value)} placeholder={t('customer.booking.emailPlaceholder')} /></label>
            {!open && <p className="safe-note" role="alert">{t('error.QUEUE_CLOSED')}</p>}
            <ErrorNote error={error} />
            <button className="btn-dark full-width" data-testid="take-ticket" disabled={busy || !open} onClick={take}>{busy ? t('common.wait') : t('customer.queue.take')} <ArrowRight size={16} /></button>
            <p className="safe-note"><ShieldCheck size={14} /> {t('customer.queue.noAccount')}</p>
          </section>
          <section className="soft-card book-card">
            <div className="label">{t('customer.queue.bookEyebrow')}</div>
            <h2>{t('customer.queue.bookTitle')}</h2>
            <p className="muted">{t('customer.queue.bookText')}</p>
            <Link href={`/q/${code}/rdv`} className="btn-light full-width" data-testid="book-link"><CalendarDays size={16} /> {t('customer.queue.book')}</Link>
          </section>
        </div>
      </CustomerShell>
    </WithVocabulary>
  );
}

// ---------------------------------------------------------------- ticket tracking (link /t/:token)

export function TicketPage({ token }: { token: string }) {
  const ticket = useApi(() => api.ticket(token), [token]);
  // the agent's call reaches the customer's screen within a few seconds
  useEffect(() => {
    const live = !ticket.data || ticket.data.status === 'WAITING' || ticket.data.status === 'CALLED';
    if (!live) return;
    const timer = setInterval(() => ticket.reload(), TICKET_REFRESH_MS);
    return () => clearInterval(timer);
  }, [ticket.data?.status]); // eslint-disable-line react-hooks/exhaustive-deps
  if (!ticket.data) return <Loading error={ticket.error} />;
  return <WithVocabulary type={ticket.data.orgType}><TicketContent token={token} ticket={ticket.data} /></WithVocabulary>;
}

function TicketContent({ token, ticket }: { token: string; ticket: PublicTicket }) {
  const t = useT();
  const [confirm, setConfirm] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const live = ticket.status === 'WAITING' || ticket.status === 'CALLED';
  const state = ticket.status === 'CALLED' ? 'turn' : ticket.status === 'WAITING' && ticket.position <= 2 ? 'near' : 'waiting';
  const cancel = () => { setConfirm(false); api.cancelTicket(token).catch(setError); };

  useEffect(() => {
    if (state === 'turn' && 'vibrate' in navigator) navigator.vibrate?.([200, 100, 200]);
  }, [state]);

  if (!live) {
    const key = ticket.status === 'SERVED' ? 'customer.ticket.served' : ticket.status === 'NO_SHOW' ? 'customer.ticket.noShow' : 'customer.ticket.cancelled';
    return (
      <CustomerShell>
        <div className="empty-state" data-testid="ticket-closed"><div className="empty-icon"><TicketIcon size={25} /></div><div className="label">{ticket.code}</div><h1>{t(key)}</h1><p className="muted">{ticket.siteName} · {ticket.queueName}</p>
          {ticket.queueCode && <Link href={`/q/${ticket.queueCode}`} className="btn-light">{t('customer.ticket.again')}</Link>}</div>
      </CustomerShell>
    );
  }
  return (
    <CustomerShell>
      <div className="ticket-page-head"><div><div className="label">{t('customer.ticket.eyebrow')}</div><h1>{t('customer.ticket.title')}</h1></div></div>
      {ticket.readOnly && <div className="offline-alert"><Clock3 size={17} /><div><b>{t('customer.unavailable.title')}</b><span>{t('customer.ticket.readOnly')}</span></div></div>}
      <article className={`live-ticket soft-card ${state === 'near' ? 'near' : state === 'turn' ? 'turn' : ''}`} data-testid="live-ticket" data-status={ticket.status}>
        <div className="live-ticket-top">
          <span className="ticket-org"><span className="org-mark tiny" style={{ background: ticket.tint, color: ticket.color }}>{ticket.shortName}</span><span><b>{ticket.siteName}</b><small>{ticket.queueName}</small></span></span>
          <Pill tone={state === 'near' ? 'amber' : 'green'}>{t(state === 'turn' ? 'customer.ticket.turn' : state === 'near' ? 'customer.ticket.near' : 'customer.ticket.inProgress')}</Pill>
        </div>
        <div className="ticket-number-area">
          <div><small>{t('customer.ticket.number')}</small><strong data-testid="ticket-code">{ticket.code}</strong><span>{t('customer.ticket.takenAt', { time: formatTime(ticket.createdAt) })}</span></div>
          <div className={`progress-ring ${state === 'turn' ? 'complete' : ''}`}><div><b data-testid="ticket-position">{state === 'turn' ? '✓' : ticket.position}</b><small>{t('customer.ticket.position')}</small></div></div>
        </div>
        <div className="ticket-status-message" role="status" aria-live="polite">
          {state === 'turn'
            ? <><CheckCircle2 size={19} /> {t('customer.ticket.goTo', { counter: ticket.counter })}</>
            : <><Clock3 size={18} /> <span>{t('customer.ticket.waitLine', { position: ticket.position, minutes: ticket.estimatedWaitMinutes })}</span></>}
        </div>
        <ErrorNote error={error} />
        {!ticket.readOnly && ticket.status === 'WAITING' && <button className="cancel-link" onClick={() => setConfirm(true)} data-testid="cancel-ticket">{t('customer.ticket.cancel')}</button>}
      </article>
      <div className="ticket-help soft-card"><div className="help-icon"><Users size={17} /></div><div><b>{t('customer.ticket.keepLinkTitle')}</b><p>{t('customer.ticket.keepLinkText')}</p></div></div>
      {confirm && <ConfirmDialog title={t('customer.ticket.cancelTitle')} message={t('customer.ticket.cancelText')} confirm={t('customer.ticket.cancelConfirm')} onClose={() => setConfirm(false)} onConfirm={cancel} />}
    </CustomerShell>
  );
}

// ---------------------------------------------------------------- free slots

/** The free slots by day (Casablanca wall-clock days and times, computed by the server). */
function SlotPicker({ slots, value, onChange }: { slots: Slot[]; value: string | null; onChange: (startsAt: string) => void }) {
  const t = useT();
  const days = useMemo(() => [...new Set(slots.map(s => s.day))], [slots]);
  const [day, setDay] = useState<string | null>(null);
  const shown = day && days.includes(day) ? day : days[0] ?? null;
  if (!days.length) return <p className="safe-note" data-testid="no-slot">{t('customer.booking.noSlot')}</p>;
  return (
    <div className="slot-picker">
      <div className="day-row" role="tablist">
        {days.slice(0, 14).map(d => <button type="button" key={d} role="tab" aria-selected={d === shown} className={`slot day ${d === shown ? 'selected' : ''}`} onClick={() => setDay(d)}>{formatShortDay(d)}</button>)}
      </div>
      <div className="slots-row" data-testid="slots">
        {slots.filter(s => s.day === shown).map(s => (
          <button type="button" key={s.startsAt} onClick={() => onChange(s.startsAt)} className={`slot ${value === s.startsAt ? 'selected' : ''}`}>{s.time}</button>
        ))}
      </div>
    </div>
  );
}

// ---------------------------------------------------------------- appointment by email (/q/:code/rdv)

export function BookingPage({ code }: { code: string }) {
  const t = useT();
  const queue = useApi(() => api.publicQueue(code), [code]);
  const slots = useApi(() => api.bookingSlots(code), [code]);
  const [startsAt, setStartsAt] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [booked, setBooked] = useState<{ token: string; startsAt: string } | null>(null);
  const q = queue.data;
  if (!q || !slots.data) return <Loading error={queue.error ?? slots.error} />;
  if (q.state === 'UNAVAILABLE' || slots.data.state === 'UNAVAILABLE') return <Unavailable />;

  const submit = (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    if (!startsAt) { setError(new ApiError(400, 'INVALID')); return; }
    const data = new FormData(e.currentTarget);
    setBusy(true); setError(null);
    api.bookAppointment(code, { email: String(data.get('email') ?? ''), name: String(data.get('name') ?? ''), reason: String(data.get('reason') ?? ''), startsAt })
      .then(a => setBooked({ token: a.token!, startsAt: a.startsAt }))
      .catch(err => { setError(err); if (err instanceof ApiError && err.code === 'SLOT_TAKEN') { setStartsAt(null); serverChanged(); } })
      .finally(() => setBusy(false));
  };

  if (booked) {
    return (
      <WithVocabulary type={q.orgType}>
        <CustomerShell>
          <div className="success-wrap" data-testid="booking-done">
            <div className="success-icon"><Check size={28} /></div>
            <div className="label">{t('customer.booking.doneEyebrow')}</div>
            <h1>{t('customer.booking.doneTitle')}</h1>
            <p><b>{formatDate(booked.startsAt)} · {formatTime(booked.startsAt)}</b><br />{q.siteName} · {q.queueName}</p>
            <p className="muted">{t('customer.booking.doneText')}</p>
            <Link href={`/rdv/${booked.token}`} className="btn-dark" data-testid="manage-link">{t('customer.booking.open')} <ArrowRight size={16} /></Link>
          </div>
        </CustomerShell>
      </WithVocabulary>
    );
  }
  return (
    <WithVocabulary type={q.orgType}>
      <CustomerShell>
        <Link href={`/q/${code}`} className="back-link">{t('customer.booking.back')}</Link>
        <form className="soft-card book-card booking-form" onSubmit={submit} data-testid="booking-form">
          <div className="label">{q.siteName} · {q.queueName}</div>
          <h2>{t('customer.booking.title')}</h2>
          <p className="muted">{t('customer.booking.text')}</p>
          <SlotPicker slots={slots.data.slots} value={startsAt} onChange={setStartsAt} />
          <label className="appointment-field">{t('customer.booking.name')}<input name="name" required maxLength={60} /></label>
          <label className="appointment-field">{t('customer.booking.email')}<input name="email" type="email" required maxLength={254} placeholder={t('customer.booking.emailPlaceholder')} /></label>
          <label className="appointment-field">{t('customer.booking.reason')}<input name="reason" maxLength={200} placeholder={q.queueName} /></label>
          <ErrorNote error={error} />
          <button type="submit" className="btn-dark full-width" disabled={busy || !startsAt} data-testid="book-submit">{busy ? t('common.wait') : t('customer.booking.submit')} <ArrowRight size={15} /></button>
          <p className="safe-note"><ShieldCheck size={14} /> {t('customer.booking.limit')}</p>
        </form>
      </CustomerShell>
    </WithVocabulary>
  );
}

// ---------------------------------------------------------------- management link (/rdv/:token)

export function ManageAppointmentPage({ token }: { token: string }) {
  const t = useT();
  const appointment = useApi(() => api.appointmentByToken(token), [token]);
  const [confirm, setConfirm] = useState(false);
  const [moving, setMoving] = useState(false);
  const [newStart, setNewStart] = useState<string | null>(null);
  const [error, setError] = useState<unknown>(null);
  const slots = useApi(() => (moving ? api.appointmentSlots(token) : Promise.resolve(null)), [token, moving]);
  const a = appointment.data;
  if (!a) return <Loading error={appointment.error} />;
  const statusKey = `appointment.status.${a.status}` as const;
  const move = () => {
    if (!newStart) return;
    setError(null);
    api.moveAppointment(token, newStart).then(() => { setMoving(false); setNewStart(null); }).catch(setError);
  };
  return (
    <WithVocabulary type={a.orgType}>
      <CustomerShell>
        <article className="upcoming-appointment soft-card manage-card" data-testid="manage-card" data-status={a.status}>
          <div className="upcoming-date"><small>{formatDate(a.startsAt, 'short')}</small><b>{formatTime(a.startsAt)}</b></div>
          <div className="upcoming-info">
            <Pill tone={a.status === 'BOOKED' ? 'green' : 'gray'}>{t(statusKey)}</Pill>
            <h3>{a.siteName ?? ''}</h3>
            <p>{[a.queueName, a.reason].filter(Boolean).join(' · ')}</p>
            <div><CalendarDays size={14} /> {formatDate(a.startsAt)} · {formatTime(a.startsAt)}</div>
            {a.address && <div><MapPin size={14} /> {a.address}, {a.city}</div>}
            <p className="muted">{t('customer.manage.for', { name: a.customerName ?? '', email: a.email })}</p>
            {a.status === 'BOOKED' && !a.canChange && <p className="safe-note">{t('customer.manage.readOnly')}</p>}
            <ErrorNote error={error} />
            {a.canChange && !moving && (
              <div className="drawer-actions">
                <button className="btn-light" onClick={() => { setError(null); setMoving(true); }} data-testid="move-appointment">{t('customer.manage.move')}</button>
                <button className="cancel-link" onClick={() => setConfirm(true)} data-testid="cancel-appointment">{t('customer.manage.cancel')}</button>
              </div>
            )}
          </div>
        </article>
        {moving && (
          <section className="soft-card book-card booking-form">
            <h2>{t('customer.manage.moveTitle')}</h2>
            {slots.data && slots.data.state === 'OPEN' ? <SlotPicker slots={slots.data.slots} value={newStart} onChange={setNewStart} /> : <p className="muted">{slots.error ? errorText(t, slots.error) : t('common.loading')}</p>}
            <div className="drawer-actions">
              <button className="btn-dark" disabled={!newStart} onClick={move} data-testid="move-confirm">{t('customer.manage.moveConfirm')}</button>
              <button className="btn-light" onClick={() => { setMoving(false); setNewStart(null); }}>{t('common.cancel')}</button>
            </div>
          </section>
        )}
        {confirm && <ConfirmDialog title={t('customer.manage.cancelTitle')} message={t('customer.manage.cancelText')} confirm={t('customer.manage.cancelConfirm')} onClose={() => setConfirm(false)} onConfirm={() => { setConfirm(false); api.cancelAppointment(token).catch(setError); }} />}
      </CustomerShell>
    </WithVocabulary>
  );
}

/**
 * Public pages for customers. No account and no login: they are reached by the QR code of a queue
 * (/q/:code) or by a link (/t/:id for a ticket, /rdv/:token for an appointment). The page only
 * sends the code it was given; the organization and the site are found by the server.
 */
import { useEffect, useState, type ReactNode } from 'react';
import { Link, useLocation } from 'wouter';
import { ArrowRight, CalendarDays, Check, CheckCircle2, Clock3, MapPin, ShieldCheck, Ticket as TicketIcon, Users } from 'lucide-react';
import { ApiError, api, type LiveTicket, type OrgType, type Ticket } from '../api';
import { VocabularyProvider, errorText, formatDate, formatTime, useT } from '../i18n';
import { useLiveUpdates } from '../shared/use-live-updates';
import { useApi } from '../shared/use-api';
import { addDays, casablancaTime, dayOf, today } from '../clock';
import { Brand, ConfirmDialog, ErrorNote, Pill, PrototypeTag } from '../shared/ui';

import { CitizenNavigation } from './CitizenDirectory';
import { workspaceTheme } from '../shared/workspace-theme';
import { tenantHost, type TenantHost } from './tenant-host';

/** The organization a citizen page speaks for: its own name and logo, never the provider's. */
function OrganizationMark({ organization }: { organization: Pick<TenantHost, 'name' | 'logoUrl'> }) {
  return <Link href="/" className="brand tenant-brand" data-testid="tenant-brand">
    {organization.logoUrl && <img className="org-mark tiny" src={organization.logoUrl} alt="" referrerPolicy="no-referrer" />}
    <span className="brand-word">{organization.name}</span>
  </Link>;
}

export function CustomerShell({ children, demo = true, color, organization }: {
  children: ReactNode; demo?: boolean; color?: string; organization?: Pick<TenantHost, 'name' | 'logoUrl'>;
}) {
  const t = useT();
  // on an organization's own address the page carries that organization's name and colors only
  const host = useApi(() => demo ? Promise.resolve(null) : tenantHost(), [demo]);
  const owner = organization ?? host.data ?? undefined;
  const neutral = !demo && (owner != null || host.loading);
  // the browser tab names the organization too
  useEffect(() => { if (owner?.name) document.title = owner.name; }, [owner?.name]);
  return (
    <div className="client-app" {...workspaceTheme(color ?? host.data?.color)}>
      <header className="client-top">{owner ? <OrganizationMark organization={owner} /> : !neutral && <Brand />}{demo && <PrototypeTag />}</header>
      <main className="client-main customer-main">{children}</main>
      <footer className="customer-foot">{owner ? owner.name : neutral ? '' : t('customer.footer')}</footer>
    </div>
  );
}

/** Same neutral page whatever the reason (suspended, not paid, closed account). */
function Unavailable({ demo = true }: { demo?: boolean }) {
  const t = useT();
  return <CustomerShell demo={demo}><div className="empty-state" data-testid="service-unavailable"><div className="empty-icon"><Clock3 size={24} /></div><h1>{t('customer.unavailable.title')}</h1><p className="muted">{t('customer.unavailable.text')}</p></div></CustomerShell>;
}

function Loading({ error, demo = true }: { error: unknown; demo?: boolean }) {
  const t = useT();
  return <CustomerShell demo={demo}><div className="empty-state"><p className="muted">{error ? errorText(t, error) : t('common.loading')}</p></div></CustomerShell>;
}

function WithVocabulary({ type, children }: { type: OrgType; children: ReactNode }) {
  return <VocabularyProvider type={type}>{children}</VocabularyProvider>;
}

// ---------------------------------------------------------------- queue page (from the QR code)

export function PublicQueuePage({ code }: { code: string }) {
  const queue = useApi(() => api.publicQueue(code), [code]);
  if (!queue.data) return <Loading error={queue.error} />;
  if (!queue.data.available) return <WithVocabulary type={queue.data.orgType}><Unavailable /></WithVocabulary>;
  return <WithVocabulary type={queue.data.orgType}><QueueContent code={code} /></WithVocabulary>;
}

function QueueContent({ code }: { code: string }) {
  const t = useT();
  const [, navigate] = useLocation();
  const { data: q } = useApi(() => api.publicQueue(code), [code]);
  const [name, setName] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  if (!q) return null;
  const take = () => {
    setBusy(true); setError(null);
    api.takeTicket(code, name).then(ticket => navigate(`/t/${ticket.id}`)).catch(e => { setError(e); setBusy(false); });
  };
  return (
    <CustomerShell>
      <div className="detail-hero soft-card">
        <div className="detail-org-top">
          <span className="org-mark large" style={{ background: q.tint, color: q.color }}>{q.shortName}</span>
          <div><Pill tone={q.open ? 'green' : 'amber'}>{q.open ? t('customer.queue.openHours', { from: q.opensAt, to: q.closesAt }) : t('customer.queue.closed')}</Pill><h1>{q.siteName}</h1><p>{q.queueName}</p></div>
        </div>
        <div className="detail-address"><MapPin size={15} />{q.address}, {q.city}</div>
        <div className="detail-queue-stats">
          <div><small>{t('customer.queue.waiting')}</small><b>{t('customer.queue.people', { n: q.waiting })}</b></div>
          <div><small>{t('customer.queue.estimate')}</small><b>{t('common.minutes', { n: q.estimatedWaitMinutes })}</b></div>
        </div>
      </div>
      <div className="detail-columns">
        <section className="soft-card queue-picker">
          <div className="label">{t('customer.queue.joinEyebrow')}</div>
          <h2>{t('customer.queue.joinTitle')}</h2>
          <label className="appointment-field">{t('customer.queue.nameLabel')}<input value={name} maxLength={40} onChange={e => setName(e.target.value)} placeholder={t('customer.queue.namePlaceholder')} /></label>
          {!q.open && <p className="safe-note" role="alert">{t('error.QUEUE_CLOSED')}</p>}
          <ErrorNote error={error} />
          <button className="btn-dark full-width" data-testid="take-ticket" disabled={busy || !q.open} onClick={take}>{busy ? t('common.wait') : t('customer.queue.take')} <ArrowRight size={16} /></button>
          <p className="safe-note"><ShieldCheck size={14} /> {t('customer.queue.noAccount')}</p>
        </section>
        <section className="soft-card book-card">
          <div className="label">{t('customer.queue.bookEyebrow')}</div>
          <h2>{t('customer.queue.bookTitle')}</h2>
          <p className="muted">{t('customer.queue.bookText')}</p>
          <Link href={`/q/${code}/rdv`} className="btn-light full-width"><CalendarDays size={16} /> {t('customer.queue.book')}</Link>
        </section>
      </div>
    </CustomerShell>
  );
}

// ---------------------------------------------------------------- ticket tracking (link /t/:id)

export function TicketPage({ id }: { id: string }) {
  const ticket = useApi(() => api.ticket(id), [id]);
  if (!ticket.data) return <Loading error={ticket.error} />;
  return <WithVocabulary type={ticket.data.orgType}><TicketContent ticket={ticket.data} /></WithVocabulary>;
}

export function LiveTicketPage({ id }: { id: string }) {
  const ticket = useApi(() => api.liveTicket(id), [id]);
  useLiveUpdates('/api/public/live/tickets/' + encodeURIComponent(id), ticket.reload);
  if (!ticket.data) return <CustomerShell demo={false}><CitizenNavigation current="ticket" />
    <section className="soft-card book-card" aria-live="polite">
      <h1>Mon ticket</h1>
      <ErrorNote error={ticket.error} />
      {ticket.error != null ? <button className="btn-light" onClick={ticket.reload}>Réessayer</button> : <p>Chargement du ticket…</p>}
    </section>
  </CustomerShell>;
  return <TicketContent key={id} ticket={ticket.data} demo={false} />;
}

function walkInRequestId() {
  const bytes = window.crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');
  return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-');
}

export function LiveQueuePage({ code, authenticated = false }: { code: string; authenticated?: boolean }) {
  const [requestId] = useState(walkInRequestId);
  const t = useT();
  const [, navigate] = useLocation();
  const { data: queue, error: loadError } = useApi(() => api.liveQueue(code), [code]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);

  if (!queue) return <Loading error={loadError} demo={false} />;
  if (!queue.available) return <Unavailable demo={false} />;
  const proof = new URLSearchParams(window.location.search).get('proof') ?? undefined;
  const missingArrival = queue.arrivalRequired && !proof;

  async function take(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const fields = new FormData(event.currentTarget);
    setBusy(true);
    setError(null);
    try {
      const name = String(fields.get('name') ?? '');
      const ticket = authenticated ? await api.takeCitizenTicket(code,name,proof,requestId)
        : await api.takeLiveTicket(code,name,String(fields.get('email') ?? ''),proof,requestId);
      navigate(`/ticket/${ticket.id}`);
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  return (
    <CustomerShell demo={false} color={queue.color}>
      <form className="soft-card queue-picker" onSubmit={take}>
        <h1>{queue.queueName}</h1>
        <p>{t('customer.queue.people', { n: queue.waiting })} · {queue.estimatedWaitMinutes == null ? 'Estimation indisponible' : t('common.minutes', { n: queue.estimatedWaitMinutes })}</p>
        <label className="appointment-field">{t('customer.queue.nameLabel')}<input name="name" maxLength={80} /></label>
        {!authenticated && <label className="appointment-field">{t('customer.queue.emailOptional')}<input name="email" type="email" maxLength={254} /></label>}
        {!queue.open && <p role="alert">{t('error.QUEUE_CLOSED')}</p>}
        {missingArrival && <p>{t('customer.arrival.scanRequired')}</p>}
        <ErrorNote error={error} />
        {queue.appointmentEnabled !== false && <Link href={'/queue/' + code + '/book'} className="btn-light">{t('customer.queue.book')}</Link>}
        <button className="btn-dark full-width" disabled={busy || !queue.open || missingArrival}>{t(busy ? 'common.wait' : 'customer.queue.take')}</button>
      </form>
    </CustomerShell>
  );
}

export function LiveBookingPage({ code, citizenEmail }: { code: string; citizenEmail?: string }) {
  const t = useT();
  const [, navigate] = useLocation();
  const [day, setDay] = useState(today);
  const [selection, setSelection] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  // until the citizen picks a date, open on the first day with a free slot (today may be over)
  const [searching, setSearching] = useState(true);
  const slots = useApi(() => api.liveSlots(code, day).then(found => ({ ...found, forDay: day })), [code, day]);
  const available = slots.data?.available.filter(at => at && dayOf(at) === day) ?? [];
  const selected = available.includes(selection) ? selection : '';
  useEffect(() => {
    if (!searching || slots.loading) return;
    if (!slots.error && slots.data?.forDay !== day) return; // the answer for the previous day
    if (slots.error || available.length > 0 || day >= addDays(today(), 14)) setSearching(false);
    else setDay(addDays(day, 1));
  }, [searching, slots.loading, slots.error, slots.data, available.length, day]);

  async function submit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!selected || busy) return;
    const fields = new FormData(event.currentTarget);
    setBusy(true);
    setError(null);
    try {
      const input = {
        name: String(fields.get('name') ?? ''),
        email: String(fields.get('email') ?? ''),
        reason: String(fields.get('reason') ?? ''),
        startsAt: selected,
      };
      if (citizenEmail !== undefined) {
        await api.bookAsCitizen(code, input);
        navigate('/citizen', { replace: true });
      } else {
        const booking = await api.bookLive(code, input);
        navigate('/booking/' + booking.token, { replace: true });
      }
    } catch (failure) {
      setError(failure);
      slots.reload();
    } finally {
      setBusy(false);
    }
  }

  return <CustomerShell demo={false} color={slots.data?.color}>
    <Link href={'/queue/' + code} className="back-link">{t('customer.booking.back')}</Link>
    <form className="soft-card book-card booking-form" onSubmit={submit}>
      <h1>{t('customer.booking.title')}</h1>
      {citizenEmail === undefined && <Link href={'/citizen/book/' + encodeURIComponent(code)}
        className="btn-light">{t('customer.citizen.bookWithAccount')}</Link>}
      {slots.data && <p>{slots.data.queueName}</p>}
      <label className="appointment-field">{t('customer.booking.date')}<input type="date" min={today()}
        max={addDays(today(), 30)} required value={day} onChange={event => {
          if (event.target.value) setDay(event.target.value);
          setSearching(false);
          setSelection('');
          setError(null);
        }} /></label>
      <div className="slots-row">
        {available.map(at => <button type="button" key={at} aria-pressed={at === selected}
          className={'slot' + (at === selected ? ' selected' : '')} onClick={() => setSelection(at)}>{formatTime(at)}</button>)}
      </div>
      {!searching && !slots.loading && !slots.error && available.length === 0 && <p>{t('customer.booking.noSlots')}</p>}
      <label className="appointment-field">{t('customer.booking.name')}<input name="name" required maxLength={120} /></label>
      <label className="appointment-field">{t('customer.booking.email')}<input name="email" type="email" required maxLength={254} defaultValue={citizenEmail} /></label>
      <label className="appointment-field">{t('customer.booking.reason')}<input name="reason" maxLength={500} /></label>
      <ErrorNote error={error ?? slots.error} />
      <button className="btn-dark full-width" disabled={!selected || busy}>{t(busy ? 'common.wait' : 'customer.booking.submit')}</button>
    </form>
  </CustomerShell>;
}

export function LiveManagePage({ token }: { token: string }) {
  const t = useT();
  const appointment = useApi(() => api.findLiveAppointment(token), [token]);
  const [error, setError] = useState<unknown>(null);
  const [confirm, setConfirm] = useState(false);
  const [busy, setBusy] = useState(false);
  if (!appointment.data) return <Loading error={appointment.error} demo={false} />;
  const { startsAt, status, ticketId } = appointment.data;

  async function cancel() {
    setConfirm(false);
    setBusy(true);
    setError(null);
    try {
      await api.cancelLiveAppointment(token);
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  return <CustomerShell demo={false}>
    <article className="soft-card book-card booking-form">
      <h1>{t('appointment.status.' + status as 'appointment.status.BOOKED')}</h1>
      <p>{formatDate(startsAt)} <b>{formatTime(startsAt)}</b></p>
      <p>{t('customer.manage.keepPrivate')}</p>
      <ErrorNote error={error} />
      {ticketId ? <Link href={'/ticket/' + ticketId} className="btn-dark">{t('customer.manage.openTicket')}</Link> :
        status === 'BOOKED' && <p>{t('customer.manage.scanArrival')}</p>}
      {status === 'BOOKED' && !ticketId && Date.parse(startsAt) > Date.now() &&
        <button className="btn-light" onClick={() => setConfirm(true)} disabled={busy}>{t('customer.manage.cancel')}</button>}
    </article>
    {confirm && <ConfirmDialog title={t('customer.manage.cancelTitle')} message={t('customer.manage.cancelText')}
      confirm={t('customer.manage.cancel')} onClose={() => setConfirm(false)} onConfirm={cancel} />}
  </CustomerShell>;
}

/**
 * The entrance QR code: the citizen confirms the arrival with the account the appointment was booked
 * with (every booking needs one), or takes a ticket without appointment.
 */
export function LiveArrivalPage({ proof }: { proof: string }) {
  const t = useT();
  const organization = new URLSearchParams(window.location.search).get('organization');
  const publicWorkspace = organization && /^org-[0-9a-f-]{36}$/.test(organization)
    ? '/o/' + organization + '?proof=' + encodeURIComponent(proof) : null;
  return <CustomerShell demo={false}>
    <section className="soft-card book-card booking-form">
      <h1>{t('customer.arrival.title')}</h1>
      <Link href={'/citizen?proof=' + encodeURIComponent(proof)} className="btn-dark">{t('customer.citizen.arriveWithAccount')}</Link>
      {publicWorkspace && <Link href={publicWorkspace} className="btn-light">{t('customer.arrival.walkIn')}</Link>}
    </section>
  </CustomerShell>;
}

function TicketContent({ ticket, demo = true }: { ticket: Ticket | LiveTicket; demo?: boolean }) {
  const t = useT();
  const [confirm, setConfirm] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [departing, setDeparting] = useState(false);
  const [departureConfirmed, setDepartureConfirmed] = useState(false);
  const departed = departureConfirmed || ('departedAt' in ticket && Boolean(ticket.departedAt));
  const siteName = 'siteName' in ticket ? ticket.siteName : '';
  const inService = ticket.status === 'IN_SERVICE';
  const live = inService || ticket.status === 'WAITING' || ticket.status === 'CALLED';
  const state = inService || ticket.status === 'CALLED' ? 'turn' : ticket.status === 'WAITING' && ticket.position <= 2 ? 'near' : 'waiting';
  const cancel = () => { setConfirm(false); (demo ? api.cancelTicket(ticket.id) : api.cancelLiveTicket(ticket.id)).catch(setError); };

  if (!live) {
    const key = ticket.status === 'SERVED' ? 'customer.ticket.served' : ticket.status === 'NO_SHOW' ? 'customer.ticket.noShow' : 'customer.ticket.cancelled';
    const depart = async () => {
      setDeparting(true);
      setError(null);
      try {
        await api.confirmDeparture(ticket.id);
        setDepartureConfirmed(true);
      } catch (failure) {
        setError(failure);
      } finally {
        setDeparting(false);
      }
    };
    return <CustomerShell demo={demo}>{!demo && <CitizenNavigation current="ticket" />}<div className="empty-state">
      <div className="empty-icon"><TicketIcon size={25} /></div><div className="label">{ticket.code}</div><h1>{t(key)}</h1>
      <p className="muted">{siteName ? `${siteName} · ` : ''}{ticket.queueName}</p>
      <ErrorNote error={error} />
      {departed && <p role="status">{t('customer.ticket.departureConfirmed')}</p>}
      {!demo && ticket.status === 'SERVED' && !ticket.readOnly && !departed &&
        <button className="btn-dark" onClick={depart} disabled={departing}>{t('customer.ticket.confirmDeparture')}</button>}
    </div></CustomerShell>;
  }
  return (
    <CustomerShell demo={demo}>
      {!demo && <CitizenNavigation current="ticket" />}
      <div className="ticket-page-head"><div><div className="label">{t('customer.ticket.eyebrow')}</div><h1>{t('customer.ticket.title')}</h1></div></div>
      {ticket.readOnly && <div className="offline-alert"><Clock3 size={17} /><div><b>{t('customer.unavailable.title')}</b><span>{t('customer.ticket.readOnly')}</span></div></div>}
      <article className={`live-ticket soft-card ${state === 'near' ? 'near' : state === 'turn' ? 'turn' : ''}`}>
        <div className="live-ticket-top">
          <span className="ticket-org">{'shortName' in ticket && <span className="org-mark tiny" style={{ background: ticket.tint, color: ticket.color }}>{ticket.shortName}</span>}<span><b>{siteName || ticket.queueName}</b>{siteName && <small>{ticket.queueName}</small>}</span></span>
          <Pill tone={state === 'near' ? 'amber' : 'green'}>{t(inService ? 'org.counter.inService' : state === 'turn' ? 'customer.ticket.turn' : state === 'near' ? 'customer.ticket.near' : 'customer.ticket.inProgress')}</Pill>
        </div>
        <div className="ticket-number-area">
          <div><small>{t('customer.ticket.number')}</small><strong data-testid="ticket-code">{ticket.code}</strong><span>{t('customer.ticket.takenAt', { time: formatTime(ticket.createdAt) })}</span></div>
          <div className={`progress-ring ${state === 'turn' ? 'complete' : ''}`}><div><b>{state === 'turn' ? '✓' : ticket.position}</b><small>{t('customer.ticket.position')}</small></div></div>
        </div>
        <div className="ticket-status-message" role="status">
          {inService ? <><CheckCircle2 size={19} /> {t('org.counter.inService')}</> : state === 'turn'
            ? <><CheckCircle2 size={19} /> {ticket.counter ? t('customer.ticket.goTo', { counter: ticket.counter }) : 'Guichet indisponible'}</>
            : <><Clock3 size={18} /> <span>{ticket.estimatedWaitMinutes == null ? 'Estimation indisponible' : t('customer.ticket.waitLine', { position: ticket.position, minutes: ticket.estimatedWaitMinutes })}</span></>}
        </div>
        {ticket.status === 'CALLED' && 'callExpiresAt' in ticket && ticket.callExpiresAt && <p>Présentez-vous avant {formatTime(ticket.callExpiresAt)}.</p>}
        {ticket.status === 'WAITING' && !demo && <p className="muted">
          {'estimatedAt' in ticket && ticket.estimatedAt ? 'Estimation mise à jour à ' + formatTime(ticket.estimatedAt) : 'Heure de mise à jour indisponible'}
        </p>}
        <ErrorNote error={error} />
        {!ticket.readOnly && ticket.status === 'WAITING' && <button className="cancel-link" onClick={() => setConfirm(true)}>{t('customer.ticket.cancel')}</button>}
      </article>
      <div className="ticket-help soft-card"><div className="help-icon"><Users size={17} /></div><div><b>{t('customer.ticket.keepLinkTitle')}</b><p>{t('customer.ticket.keepLinkText')}</p></div></div>
      {demo && <button className="proto-action" onClick={() => api.prototype.simulateCall(ticket.id)}>{t('proto.simulateCall')}</button>}
      {confirm && <ConfirmDialog title={t('customer.ticket.cancelTitle')} message={t('customer.ticket.cancelText')} confirm={t('customer.ticket.cancelConfirm')} onClose={() => setConfirm(false)} onConfirm={cancel} />}
    </CustomerShell>
  );
}

// ---------------------------------------------------------------- appointment by email (/q/:code/rdv)

const SLOTS = ['09:00', '09:30', '10:00', '10:30', '11:00', '14:00', '14:30', '15:00'];

export function BookingPage({ code }: { code: string }) {
  const queue = useApi(() => api.publicQueue(code), [code]);
  if (!queue.data) return <Loading error={queue.error} />;
  if (!queue.data.available) return <WithVocabulary type={queue.data.orgType}><Unavailable /></WithVocabulary>;
  return <WithVocabulary type={queue.data.orgType}><BookingContent code={code} siteName={queue.data.siteName} queueName={queue.data.queueName} /></WithVocabulary>;
}

function BookingContent({ code, siteName, queueName }: { code: string; siteName: string; queueName: string }) {
  const t = useT();
  // days and slots are Casablanca wall-clock times, whatever the phone's time zone
  const [day, setDay] = useState(() => addDays(today(), 1));
  const [slot, setSlot] = useState(SLOTS[1]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [link, setLink] = useState<string | null>(null);
  const submit = (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const data = new FormData(e.currentTarget);
    setBusy(true); setError(null);
    api.bookAppointment(code, {
      email: String(data.get('email') ?? ''), name: String(data.get('name') ?? ''), reason: String(data.get('reason') ?? ''),
      startsAt: casablancaTime(day, slot),
    }).then(booking => setLink(booking.manageLink)).catch(setError).finally(() => setBusy(false));
  };
  if (link) {
    return (
      <CustomerShell>
        <div className="success-wrap">
          <div className="success-icon"><Check size={28} /></div>
          <div className="label">{t('customer.booking.doneEyebrow')}</div>
          <h1>{t('customer.booking.doneTitle')}</h1>
          <p className="muted">{t('customer.booking.doneText')}</p>
          <div className="proto-note"><PrototypeTag /> {t('customer.booking.protoLink')}</div>
          <Link href={link} className="btn-dark" data-testid="manage-link">{t('customer.booking.open')} <ArrowRight size={16} /></Link>
        </div>
      </CustomerShell>
    );
  }
  return (
    <CustomerShell>
      <Link href={`/q/${code}`} className="back-link">{t('customer.booking.back')}</Link>
      <form className="soft-card book-card booking-form" onSubmit={submit}>
        <div className="label">{siteName} · {queueName}</div>
        <h2>{t('customer.booking.title')}</h2>
        <p className="muted">{t('customer.booking.text')}</p>
        <label className="appointment-field">{t('customer.booking.date')}<input type="date" min={today()} value={day} onChange={e => setDay(e.target.value)} required /></label>
        <div className="slots-row">{SLOTS.map(time => <button type="button" key={time} onClick={() => setSlot(time)} className={`slot ${slot === time ? 'selected' : ''}`}>{time}</button>)}</div>
        <label className="appointment-field">{t('customer.booking.name')}<input name="name" required maxLength={60} /></label>
        <label className="appointment-field">{t('customer.booking.email')}<input name="email" type="email" required placeholder={t('customer.booking.emailPlaceholder')} /></label>
        <label className="appointment-field">{t('customer.booking.reason')}<input name="reason" maxLength={200} placeholder={queueName} /></label>
        <ErrorNote error={error} />
        <button type="submit" className="btn-dark full-width" disabled={busy}>{busy ? t('common.wait') : t('customer.booking.submit')} <ArrowRight size={15} /></button>
        <p className="safe-note"><ShieldCheck size={14} /> {t('customer.booking.limit')}</p>
      </form>
    </CustomerShell>
  );
}

// ---------------------------------------------------------------- management link (/rdv/:token)

export function ManageAppointmentPage({ token }: { token: string }) {
  const appointment = useApi(() => api.appointmentByToken(token), [token]);
  if (!appointment.data) return <Loading error={appointment.error} />;
  return <WithVocabulary type={appointment.data.orgType}><ManageContent token={token} /></WithVocabulary>;
}

function ManageContent({ token }: { token: string }) {
  const t = useT();
  const { data: a } = useApi(() => api.appointmentByToken(token), [token]);
  const [confirm, setConfirm] = useState(false);
  const [error, setError] = useState<unknown>(null);
  if (!a) return null;
  const statusKey = a.status === 'BOOKED' ? 'appointment.status.BOOKED' : a.status === 'CANCELLED' ? 'appointment.status.CANCELLED' : a.status === 'COMPLETED' ? 'appointment.status.COMPLETED' : 'appointment.status.NO_SHOW';
  return (
    <CustomerShell>
      <article className="upcoming-appointment soft-card manage-card">
        <div className="upcoming-date"><small>{formatDate(a.startsAt, 'short')}</small><b>{formatTime(a.startsAt)}</b></div>
        <div className="upcoming-info">
          <Pill tone={a.status === 'BOOKED' ? 'green' : 'gray'}>{t(statusKey)}</Pill>
          <h3>{a.siteName}</h3>
          <p>{a.queueName} · {a.reason}</p>
          <div><CalendarDays size={14} /> {formatDate(a.startsAt)} · {formatTime(a.startsAt)}</div>
          <p className="muted">{t('customer.manage.for', { name: a.customerName, email: a.email })}</p>
          {a.readOnly && <p className="safe-note">{t('customer.manage.readOnly')}</p>}
          <ErrorNote error={error} />
          {a.status === 'BOOKED' && !a.readOnly && <button className="cancel-link" onClick={() => setConfirm(true)}>{t('customer.manage.cancel')}</button>}
        </div>
      </article>
      {confirm && <ConfirmDialog title={t('customer.manage.cancelTitle')} message={t('customer.manage.cancelText')} confirm={t('customer.manage.cancelConfirm')} onClose={() => setConfirm(false)} onConfirm={() => { setConfirm(false); api.cancelAppointmentByToken(token).catch(setError); }} />}
    </CustomerShell>
  );
}

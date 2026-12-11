import { useState } from 'react';
import { Link, useLocation } from 'wouter';
import { ApiError, api, type LiveAppointment } from '../api';
import { http } from '../http';
import { login, logout, registerCitizen } from '../auth';
import { formatDate, formatTime, useT } from '../i18n';
import { useApi } from '../shared/use-api';
import { addDays, dayOf, today } from '../clock';
import { ConfirmDialog, ErrorNote, Modal } from '../shared/ui';
import { CustomerShell, LiveBookingPage, LiveQueuePage } from './CustomerPages';

import { CitizenNavigation } from './CitizenDirectory';

function AccountRequired({ path, loading, error, current = 'appointments' }: { path: string; loading: boolean; error: unknown; current?: 'services' | 'appointments' | 'arrival' }) {
  const t = useT();
  const [failure, setFailure] = useState<unknown>(null);
  const [saving, setSaving] = useState(false);
  if (error instanceof ApiError && error.code === 'ORGANIZATION_REQUIRED') return <CustomerShell demo={false}>
    <section className="soft-card book-card" data-testid="no-organization"><h1>Mon espace</h1>
      <p>Votre espace se trouve à l’adresse de votre organisation : ouvrez le lien ou le QR code qu’elle vous a communiqué.</p></section>
  </CustomerShell>;
  if (error instanceof ApiError && error.code === 'ENROLLMENT_REQUIRED') return <CustomerShell demo={false}>
    <section className="soft-card book-card"><h1>Inscription auprès de cette organisation</h1>
      <button className="btn-dark" disabled={saving} onClick={async () => {
        setSaving(true);
        try { await http('POST', '/api/citizen/enrollment'); window.location.reload(); }
        catch (cause) { setFailure(cause); setSaving(false); }
      }}>Confirmer mon inscription</button><ErrorNote error={failure} /></section>
  </CustomerShell>;
  return <CustomerShell demo={false}>
    <CitizenNavigation current={current} />
    <section className="soft-card book-card booking-form">
      <h1>{t('customer.citizen.title')}</h1>
      {loading ? <p>{t('common.loading')}</p> :
        <>
          {!(error instanceof ApiError && error.status === 401) && <ErrorNote error={error} />}
          <button className="btn-dark" onClick={() => login(path)}>{t('customer.citizen.login')}</button>
          <button className="btn-light" onClick={() => registerCitizen(path)}>{t('customer.citizen.register')}</button>
        </>}
    </section>
  </CustomerShell>;
}

function selectCitizenTenant() {
  const org = new URLSearchParams(window.location.search).get('organization');
  if (org && /^org-[a-f0-9-]{36}$/.test(org)) sessionStorage.setItem('tiko.citizen-tenant', org.slice(4));
}

export function CitizenTicketArrivalPage({ code }: { code: string }) {
  selectCitizenTenant();
  const profile = useApi(api.citizenMe, []);
  if (!profile.data) return <AccountRequired path={window.location.pathname + window.location.search}
    loading={profile.loading} error={profile.error} current="arrival" />;
  return <LiveQueuePage key={code} code={code} authenticated />;
}

export function CitizenBookingPage({ code }: { code: string }) {
  selectCitizenTenant();
  const profile = useApi(api.citizenMe, []);
  if (!profile.data) return <AccountRequired path={'/citizen/book/' + encodeURIComponent(code) + window.location.search}
    loading={profile.loading} error={profile.error} current="services" />;
  return <LiveBookingPage key={code} code={code} citizenEmail={profile.data.email} />;
}

export function CitizenPage() {
  selectCitizenTenant();
  const profile = useApi(api.citizenMe, []);
  const proof = new URLSearchParams(window.location.search).get('proof');
  if (!profile.data) return <AccountRequired path={'/citizen' + window.location.search}
    loading={profile.loading} error={profile.error} />;
  return <CitizenAppointments email={profile.data.email} proof={proof} />;
}

function CitizenAppointments({ email, proof }: { email: string; proof: string | null }) {
  const t = useT();
  const [, navigate] = useLocation();
  const bookings = useApi(api.citizenBookings, []);
  const tickets = useApi(api.citizenTickets, []);
  const [selected, setSelected] = useState<LiveAppointment | null>(null);
  const [rescheduling, setRescheduling] = useState<LiveAppointment | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);

  async function act(id: string, arrival: boolean) {
    setSelected(null);
    setBusy(true);
    setError(null);
    try {
      if (arrival && proof) {
        const booking = await api.checkInCitizenBooking(id, proof);
        bookings.reload(); tickets.reload();
        if (booking.ticketId) navigate('/ticket/' + booking.ticketId, { replace: true });
      } else {
        await api.cancelCitizenBooking(id);
        bookings.reload();
      }
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  return <CustomerShell demo={false}>
    <CitizenNavigation current={proof ? 'arrival' : 'appointments'} />
    <section className="soft-card book-card booking-form">
      <h1>{t('customer.citizen.bookings')}</h1>
      <p>{email}</p>
      {!proof && <Link href="/citizen/services" className="btn-dark" data-testid="book-appointment">{t('customer.citizen.book')}</Link>}
      <button className="btn-light" onClick={logout}>{t('customer.citizen.logout')}</button>
      {proof && <p>{t('customer.citizen.chooseArrival')}</p>}
      {bookings.loading && <p>{t('common.loading')}</p>}
      {bookings.data?.length === 0 && <p>{t('customer.citizen.noBookings')}</p>}
      <ErrorNote error={error ?? bookings.error} />
      {bookings.data?.map(booking => {
        const open = booking.status === 'BOOKED' && !booking.ticketId;
        return <article key={booking.id} className="soft-card book-card">
          {booking.serviceName && <h2>{booking.serviceName}</h2>}
          <p>{formatDate(booking.startsAt)} <strong>{formatTime(booking.startsAt)}</strong></p>
          <p>{t(('appointment.status.' + booking.status) as 'appointment.status.BOOKED')}</p>
          {booking.ticketId && <Link href={'/ticket/' + booking.ticketId} className="btn-light">{t('customer.manage.openTicket')}</Link>}
          {open && proof && Math.abs(Date.parse(booking.startsAt) - Date.now()) <= 15 * 60 * 1000 &&
            <button className="btn-dark" disabled={busy} onClick={() => void act(booking.id, true)}>{t('customer.arrival.confirm')}</button>}
          {open && proof && Math.abs(Date.parse(booking.startsAt) - Date.now()) > 15 * 60 * 1000 &&
            <p data-testid="arrival-window">{Date.parse(booking.startsAt) > Date.now()
              ? `Arrivée possible à partir du ${formatDate(new Date(Date.parse(booking.startsAt) - 15 * 60 * 1000).toISOString())} à ${formatTime(new Date(Date.parse(booking.startsAt) - 15 * 60 * 1000).toISOString())} (15 minutes avant le rendez-vous).`
              : 'Le délai pour valider l’arrivée est dépassé (15 minutes après le rendez-vous).'}</p>}
          {open && !proof && Date.parse(booking.startsAt) > Date.now() &&
            <><button className="btn-light" disabled={busy} onClick={() => setRescheduling(booking)}>Changer le créneau</button>
              <button className="btn-light" disabled={busy} onClick={() => setSelected(booking)}>{t('customer.manage.cancel')}</button></>}
        </article>;
      })}
    </section>
    {!proof && <section className="soft-card book-card">
      <h2>Mes tickets</h2>
      <ErrorNote error={tickets.error} />
      {tickets.data?.map(ticket => <article className="public-link-row" key={ticket.id}>
        <span>{ticket.code} · {formatDate(ticket.createdAt)}</span>
        <Link className="btn-light" href={'/ticket/' + ticket.id}>Suivre le ticket</Link>
      </article>)}
      {tickets.data?.length === 0 && bookings.data && !bookings.data.some(booking => booking.ticketId) && <p>Aucun ticket associé à vos rendez-vous.</p>}
      {bookings.data?.filter(booking => booking.ticketId).map(booking => <article className="public-link-row" key={booking.id}>
        <span>{booking.serviceName ?? 'Rendez-vous'} · {formatDate(booking.startsAt)}</span>
        <Link className="btn-light" href={'/ticket/' + booking.ticketId}>Suivre le ticket</Link>
      </article>)}
    </section>}
    {rescheduling && <RescheduleBooking booking={rescheduling} close={() => setRescheduling(null)} />}
    {selected && <ConfirmDialog title={t('customer.manage.cancelTitle')} message={t('customer.manage.cancelText')}
      confirm={t('customer.manage.cancel')} onClose={() => setSelected(null)} onConfirm={() => act(selected.id, false)} />}
  </CustomerShell>;
}

function RescheduleBooking({ booking, close }: { booking: LiveAppointment; close: () => void }) {
  const [day, setDay] = useState(() => dayOf(booking.startsAt));
  const [selected, setSelected] = useState('');
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const slots = useApi(() => api.citizenBookingSlots(booking.id, day), [booking.id, day]);
  const available = slots.data?.available.filter(slot => dayOf(slot) === day && slot !== booking.startsAt) ?? [];

  async function submit() {
    if (busy || !available.includes(selected)) return;
    setBusy(true);
    setError(null);
    try {
      await api.rescheduleCitizenBooking(booking.id, selected);
      close();
    } catch (failure) {
      setError(failure);
      slots.reload();
    } finally {
      setBusy(false);
    }
  }

  return <Modal eyebrow="Mes rendez-vous" title="Changer le créneau" onClose={close}
    onSubmit={submit} submitLabel="Enregistrer" busy={busy || !available.includes(selected)} error={error ?? slots.error}>
    <label>Date<input type="date" required min={today()} max={addDays(today(), 30)} value={day} onChange={event => {
      if (event.target.value) setDay(event.target.value);
      setSelected('');
    }} /></label>
    {slots.loading && <p role="status">Chargement des créneaux…</p>}
    {!slots.loading && !slots.error && !available.length && <p>Aucun autre créneau disponible ce jour.</p>}
    <div className="slots-row">{available.map(slot => <button type="button" key={slot}
      className={'slot' + (selected === slot ? ' selected' : '')} aria-pressed={selected === slot}
      onClick={() => setSelected(slot)}>{formatTime(slot)}</button>)}</div>
  </Modal>;
}

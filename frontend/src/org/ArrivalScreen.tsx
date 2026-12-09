import { useEffect, useState } from 'react';
import { QRCodeSVG } from 'qrcode.react';
import { useOrg } from './OrgSpace';
import { api } from '../api';
import { useT } from '../i18n';
import { ErrorNote } from '../shared/ui';
import { useApi } from '../shared/use-api';

function requestUuid() {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 15) | 64;
  bytes[8] = (bytes[8] & 63) | 128;
  const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');
  return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-');
}

function AssistedArrival() {
  const { sites, session } = useOrg();
  const queues = useApi(async () => (await Promise.all(sites.map(site => api.queues(site.id)))).flat(), [sites]);
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<string | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [requestId, setRequestId] = useState(() => requestUuid());
  const available = queues.data?.filter(queue => queue.publicCode && queue.open) ?? [];

  return <form className="booking-form" onSubmit={async event => {
    event.preventDefault();
    if (busy) return;
    const data = new FormData(event.currentTarget);
    setBusy(true);
    setResult(null);
    setError(null);
    try {
      const ticket = await api.assistedArrival(String(data.get('queue')), String(data.get('name') ?? ''), requestId);
      setResult(ticket.code);
      setRequestId(requestUuid());
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }}>
    <h2>Accueil assisté sans rendez-vous</h2>
    <label className="appointment-field">Prestation<select name="queue" required defaultValue="">
      <option value="">Choisir une prestation</option>
      {available.map(queue => <option key={queue.id} value={queue.publicCode}>{queue.name}</option>)}
    </select></label>
    <label className="appointment-field">Nom (facultatif)<input name="name" maxLength={80} /></label>
    <ErrorNote error={error ?? queues.error} />
    {result && <p role="status">Ticket remis à l’accueil · <strong>{result}</strong></p>}
    <button className="btn-dark" disabled={busy || !available.length || session.user.readOnly}>Enregistrer et remettre le ticket</button>
  </form>;
}

export function ArrivalScreen() {
  const t = useT();
  const { data, error, reload } = useApi(api.organizationArrivalCode, []);
  const delay = data ? data.lifetimeSeconds * 500 : 5000;
  useEffect(() => {
    const timer = window.setInterval(reload, delay);
    return () => window.clearInterval(timer);
  }, [reload, delay]);
  // the code opens the organization's own address, wherever the staff screen is shown
  const url = data ? new URL('/arrival/' + data.proof, data.address ?? window.location.origin) : null;
  if (url && data) url.searchParams.set('organization', data.tenantSlug);
  return <section className="soft-card book-card">
    <p>{t('org.counter.arrivalInstructions')}</p>
    {url && <QRCodeSVG className="qr-box" size={320} marginSize={4} value={url.href} />}
    <ErrorNote error={error} />
    <AssistedArrival />
  </section>;
}

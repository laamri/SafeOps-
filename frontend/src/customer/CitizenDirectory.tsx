import { useState } from 'react';
import { Link, useLocation } from 'wouter';
import { useApi } from '../shared/use-api';
import { CustomerShell } from './CustomerPages';
import { PublicWorkspacePage } from './PublicWorkspace';
import { tenantHost } from './tenant-host';
import { arrivalProof } from './arrival-link';
import { QrScanner } from './QrScanner';

export function CitizenNavigation({ current }: { current: 'services' | 'appointments' | 'arrival' | 'ticket' }) {
  return <nav className="operations-tabs" aria-label="Espace citoyen">
    <Link href="/citizen/services" aria-current={current === 'services' ? 'page' : undefined}>Prestations</Link>
    <Link href="/citizen" aria-current={current === 'appointments' ? 'page' : undefined}>Mes rendez-vous</Link>
    <Link href="/citizen/arrival" aria-current={current === 'arrival' ? 'page' : undefined}>Arrivée sur place</Link>
    {current === 'ticket' && <span aria-current="page">Mon ticket</span>}
  </nav>;
}

/**
 * The services of the organization whose address the citizen opened. There is no list of the
 * provider's organizations: a citizen reaches an organization by its own address (or its QR code).
 */
export function CitizenServicesPage() {
  const host = useApi(tenantHost, []);
  const remembered = sessionStorage.getItem('tiko.citizen-tenant');
  const slug = host.data?.slug ?? (remembered && /^[a-f0-9-]{36}$/.test(remembered) ? 'org-' + remembered : null);
  if (host.loading) return <CustomerShell demo={false}><p role="status">Chargement…</p></CustomerShell>;
  if (slug) return <PublicWorkspacePage slug={slug} />;
  return <CustomerShell demo={false}>
    <section className="soft-card book-card" data-testid="no-organization">
      <h1>Prestations</h1>
      <p>Les prestations et la prise de rendez-vous se trouvent à l’adresse de votre organisation.</p>
      <p>Ouvrez le lien ou scannez le QR code qu’elle vous a communiqué.</p>
    </section>
  </CustomerShell>;
}

export function CitizenArrivalPage() {
  const [, navigate] = useLocation();
  const [invalid, setInvalid] = useState(false);
  const [scanning, setScanning] = useState(false);
  const open = (value: string) => {
    const proof = arrivalProof(value, window.location.origin);
    if (proof) navigate('/arrival/' + encodeURIComponent(proof));
    return proof !== undefined;
  };
  return <CustomerShell demo={false}>
    <CitizenNavigation current="arrival" />
    <form className="soft-card book-card booking-form" onSubmit={event => {
      event.preventDefault();
      setInvalid(!open(String(new FormData(event.currentTarget).get('link') ?? '')));
    }}>
      <h1>Enregistrer mon arrivée</h1>
      <p>Scannez le QR code affiché à l’entrée.</p>
      {scanning
        ? <><QrScanner onCode={text => { const done = open(text); setInvalid(!done); return done; }} />
          <button type="button" className="btn-light" onClick={() => setScanning(false)}>Arrêter la caméra</button></>
        : <button type="button" className="btn-dark" data-testid="start-scan" onClick={() => { setInvalid(false); setScanning(true); }}>
          Scanner le QR code</button>}
      {invalid && <p role="alert">Ce code ne correspond pas à un QR code d’entrée.</p>}
      <details className="arrival-paste">
        <summary>Ou coller le lien du QR code</summary>
        <label className="appointment-field">Lien du QR code<input name="link" required maxLength={400} onChange={() => setInvalid(false)} /></label>
        <button className="btn-light">Continuer</button>
      </details>
    </form>
  </CustomerShell>;
}

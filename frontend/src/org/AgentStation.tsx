import { useCallback, useEffect, useRef, useState } from 'react';
import { api, type AgentDesk } from '../api';
import { formatTime } from '../i18n';
import { useLiveUpdates } from '../shared/use-live-updates';
import { useApi } from '../shared/use-api';
import { ErrorNote } from '../shared/ui';
import { useOrg } from './OrgSpace';

const labels: Record<AgentDesk['state'], string> = {
  CLOSED: 'Poste fermé', AVAILABLE: 'Disponible', RESERVED: 'Citoyen appelé', BUSY: 'Prise en charge en cours',
  PAUSED: 'En pause', UNAVAILABLE: 'Guichet indisponible',
};
const sections = ['Affectation actuelle', 'Files compatibles', 'Historique'] as const;

export function AgentStationPage() {
  const { session } = useOrg();
  const stations = useApi(api.counterStations, [session.org.id]);
  const [desk, setDesk] = useState<AgentDesk | null>(null);
  const [chosen, setChosen] = useState('');
  const [tab, setTab] = useState<(typeof sections)[number]>(sections[0]);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const pending = useRef(false);
  const [elapsed, setElapsed] = useState(0);

  const refresh = useCallback(async (counter?: string, paused?: boolean, release = false, action?: () => Promise<unknown>) => {
    if (pending.current) return;
    pending.current = true;
    if (counter || paused !== undefined || release || action) setBusy(true);
    setError(null);
    try {
      if (action) await action();
      setDesk(await api.agentDesk(counter, paused, release));
      setElapsed(0);
    } catch (failure) {
      setError(failure);
    } finally {
      pending.current = false;
      setBusy(false);
    }
  }, []);

  useLiveUpdates(session.user.readOnly ? null : '/api/live/organization', refresh, true);

  useEffect(() => {
    if (session.user.readOnly) return;
    void refresh();
    const timer = window.setInterval(() => { if (document.visibilityState === 'visible') void refresh(); }, 5000);
    return () => window.clearInterval(timer);
  }, [refresh, session.user.readOnly]);

  useEffect(() => {
    const timer = window.setInterval(() => setElapsed(value => value + 1), 1000);
    return () => window.clearInterval(timer);
  }, []);

  const station = stations.data?.find(row => row.id === desk?.counterId);
  const choices = stations.data?.filter(row => row.active && !row.maintenance) ?? [];
  const selection = choices.some(row => row.id === chosen) ? chosen : choices[0]?.id;
  const current = desk?.current;
  const duration = current?.serviceStartedAt && desk
    ? Math.max(0, Math.floor((Date.parse(desk.checkedAt) - Date.parse(current.serviceStartedAt)) / 1000) + elapsed) : null;

  if (session.user.readOnly) return <div className="soft-card book-card"><p>Votre accès au poste est en lecture seule.</p></div>;
  return <>
    <section className="soft-card book-card">
      <ErrorNote error={error ?? stations.error} />
      {(error != null || stations.error != null) && <button className="btn-light" onClick={() => { stations.reload(); void refresh(); }}>Réessayer</button>}
      <h2>{station ? station.code + ' · ' + station.name : 'Mon poste'}</h2>
      <p role="status">{desk ? labels[desk.state] : 'Connexion au poste…'}</p>
      {desk?.state === 'UNAVAILABLE' && <p>Le guichet est fermé, en maintenance ou son affectation a changé.</p>}
      {stations.data?.length === 0 && !desk?.counterId && <p>Aucun guichet ne vous est affecté. Contactez votre administrateur.</p>}
      {selection && !desk?.counterId && <>
        <label className="appointment-field">Guichet habilité
          <select value={selection} onChange={event => setChosen(event.target.value)}>
            {choices.map(row => <option key={row.id} value={row.id}>{row.code} · {row.name}</option>)}
          </select>
        </label>
        <button className="btn-dark" disabled={busy} onClick={() => void refresh(selection)}>Ouvrir le poste</button>
      </>}
      {desk?.counterId && !current && <>
        {(desk.state === 'AVAILABLE' || desk.state === 'PAUSED') && <button className="btn-light" disabled={busy}
          onClick={() => void refresh(undefined, desk.state !== 'PAUSED')}>{desk?.state === 'PAUSED' ? 'Reprendre' : 'Mettre en pause'}</button>}
        <button className="btn-light" disabled={busy} onClick={() => void refresh(undefined, undefined, true)}>Fermer le poste</button>
      </>}
    </section>
    <nav className="operations-tabs" aria-label="Poste agent">{sections.map(section =>
      <button key={section} type="button" aria-pressed={tab === section} onClick={() => setTab(section)}>{section}</button>)}</nav>
    <section className="soft-card book-card">
      <h2>{tab}</h2>
      {tab === sections[0] && (current ? <>
        <h3>{current.code} · {current.serviceName}</h3>
        {current.customerName && <p>{current.customerName}</p>}
        {desk?.state === 'RESERVED' && <>
          {current.callExpiresAt && <p>Délai de présentation jusqu’à {formatTime(current.callExpiresAt)}</p>}
          <button className="btn-dark" disabled={busy} onClick={() => void refresh(undefined, undefined, false, () => api.startDeskTicket(current.id))}>Démarrer la prise en charge</button>
          <button className="btn-light" disabled={busy} onClick={() => void refresh(undefined, undefined, false, () => api.markDeskNoShow(current.id))}>Déclarer absent</button>
        </>}
        {desk?.state === 'BUSY' && <>
          <p>{duration == null ? 'Durée indisponible' : Math.floor(duration / 60) + ' min ' + duration % 60 + ' s'}</p>
          <button className="btn-dark" disabled={busy} onClick={() => void refresh(undefined, undefined, false, () => api.finishDeskTicket(current.id))}>Terminer la prise en charge</button>
        </>}
      </> : <p>{desk?.state === 'AVAILABLE' ? 'En attente d’une affectation automatique.' : 'Aucune affectation en cours.'}</p>)}
      {tab === sections[1] && (desk?.queues.length ? desk.queues.map(queue => <article className="public-link-row" key={queue.id}>
        <strong>{queue.name}</strong><span>{queue.open ? queue.waiting + ' en attente' : 'File fermée'}</span>
      </article>) : <p>Aucune file compatible pour ce poste.</p>)}
      {tab === sections[2] && (desk?.history.length ? desk.history.map(ticket => <p key={ticket.id}>{ticket.code} · {ticket.serviceName}</p>)
        : <p>Aucune prise en charge terminée.</p>)}
    </section>
  </>;
}

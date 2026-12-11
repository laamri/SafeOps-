import { useRef, useState } from 'react';
import { Link } from 'wouter';
import { api, type CounterDefinition, type ServiceDefinition } from '../api';
import { useLiveUpdates } from '../shared/use-live-updates';
import { useApi } from '../shared/use-api';
import { ErrorNote } from '../shared/ui';
import { useOrg } from './OrgSpace';
import { OrganizationResourcesPage } from './OrganizationResources';

const tabs = [
  ['supervision', 'Supervision'], ['counters', 'Guichets'], ['services', 'Prestations'], ['sharing', 'Mutualisation'],
] as const;
type Status = 'Occupé' | 'Réservé' | 'En maintenance' | 'Fermé' | 'Disponible' | 'En pause';

export function OperationsPage({ tab }: { tab?: string }) {
  const { session } = useOrg();
  const available = session.user.role === 'ORG_ADMIN' ? tabs : tabs.slice(0, 1);
  const section = available.find(([id]) => id === tab)?.[0] ?? 'supervision';
  return <>
    <nav className="operations-tabs" aria-label="Guichets et prestations">
      {available.map(([id, name]) => <Link key={id} href={'/app/operations/' + id} aria-current={id === section ? 'page' : undefined}>{name}</Link>)}
    </nav>
    {section === 'supervision' && <Supervision />}
    {(section === 'counters' || section === 'services') && <OrganizationResourcesPage key={section} section={section} />}
    {section === 'sharing' && <Sharing />}
  </>;
}

function useActivity() {
  const activity = useApi(async () => {
    const [stations, services, assignments, presence] = await Promise.all([api.counterStations(), api.organizationServices(), api.occupiedCounters(), api.counterPresence()]);
    return { stations, services, assignments, presence, checkedAt: Date.now() };
  }, []);
  useLiveUpdates('/api/live/organization', activity.reload, true);
  return activity;
}

function Supervision() {
  const activity = useActivity();
  const { session } = useOrg();
  const [filter, setFilter] = useState<Status | ''>('');
  const data = activity.data;
  if (!data) return activity.error
    ? <div className="soft-card book-card"><ErrorNote error={activity.error} /><button onClick={activity.reload} className="btn-light">Réessayer</button></div>
    : <p role="status">Chargement de la supervision…</p>;
  const rows = data.stations.map(station => {
    const current = data.assignments.find(row => row.counterId === station.id);
    const presence = data.presence.find(row => row.counterId === station.id);
    const status: Status = current ? (current.status === 'IN_SERVICE' ? 'Occupé' : 'Réservé')
      : !station.active ? 'Fermé' : station.maintenance ? 'En maintenance' : !presence ? 'Fermé' : presence.paused ? 'En pause' : 'Disponible';
    const since = current?.serviceStartedAt ?? current?.calledAt;
    return { station, current, status, elapsed: since ? Math.max(0, Math.floor((data.checkedAt - Date.parse(since)) / 60000)) : null };
  });
  const missing = data.services.filter(service => service.active && (!service.queueCode ||
    !rows.some(({ station }) => station.active && station.serviceIds.includes(service.id))));
  return <section className="soft-card book-card">
    <div className="operations-summary">
      <div><strong>{rows.filter(row => row.status === 'Disponible').length}</strong><span>Guichets disponibles</span></div>
      <div><strong>{rows.filter(row => row.current).length}</strong><span>Appels et prises en charge</span></div>
      <div><strong>{missing.length}</strong><span>Prestations sans couverture</span></div>
    </div>
    <p className="muted">Actualisé à {new Date(data.checkedAt).toLocaleTimeString('fr-FR', { timeZone: 'Africa/Casablanca' })}</p>
    <label className="appointment-field">État du guichet
      <select value={filter} onChange={event => setFilter(event.target.value as Status | '')}>
        <option value="">Tous les états</option>
        {(['Disponible', 'Réservé', 'Occupé', 'En pause', 'En maintenance', 'Fermé'] as const).map(status => <option key={status}>{status}</option>)}
      </select>
    </label>
    {!rows.length && <p>Aucun guichet configuré.</p>}
    {rows.length > 0 && !rows.some(row => !filter || row.status === filter) && <p>Aucun guichet dans cet état.</p>}
    {rows.filter(row => !filter || row.status === filter).map(({ station, current, status, elapsed }) => <article className="public-link-row" key={station.id}>
      <strong>{station.code} · {station.name}</strong><span>{status}</span>
      {current && <span>{current.serviceName} · Ticket {current.code} · {elapsed == null ? 'Durée indisponible' : elapsed + ' min'}</span>}
      {session.user.role === 'ORG_ADMIN' && <Link className="text-link" href={'/app/operations/counters?id=' + station.id}>Configuration</Link>}
    </article>)}
    {missing.map(service => <p key={service.id}>{service.name} · {service.queueCode ? 'Aucun guichet actif associé' : 'Aucune file associée'}
      {session.user.role === 'ORG_ADMIN' && <> · <Link className="text-link" href={'/app/operations/services?id=' + service.id}>Configurer</Link></>}
    </p>)}
  </section>;
}

function Sharing() {
  const activity = useActivity();
  const data = useApi(async () => ({ counters: await api.organizationCounters(), services: await api.organizationServices() }), []);
  if (!data.data) return data.error
    ? <><ErrorNote error={data.error} /><button className="btn-light" onClick={data.reload}>Réessayer</button></>
    : <p role="status">Chargement des associations…</p>;
  return <SharingGrid counters={data.data.counters} services={data.data.services} available={activity.data ? new Set(activity.data.presence.filter(row => !row.paused && !activity.data?.assignments.some(ticket => ticket.counterId === row.counterId)).map(row => row.counterId)) : null} reload={data.reload} />;
}

function SharingGrid({ counters, services, available, reload }: { counters: CounterDefinition[]; services: ServiceDefinition[]; available: Set<string> | null; reload: () => void }) {
  const [draft, setDraft] = useState<Record<string, Record<string, boolean>>>({});
  const expected = useRef<Record<string, string[]>>({});
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [saved, setSaved] = useState(false);
  const selected = (counter: CounterDefinition, id: string) => draft[counter.id]?.[id] ?? counter.serviceIds.includes(id);
  const pending = Object.keys(draft).length > 0;

  function toggle(counter: CounterDefinition, id: string, checked: boolean) {
    expected.current[counter.id] ??= counter.serviceIds;
    setSaved(false);
    setDraft(previous => ({ ...previous, [counter.id]: { ...previous[counter.id], [id]: checked } }));
  }

  async function save() {
    if (busy || !pending) return;
    setBusy(true);
    setError(null);
    try {
      await api.saveCounterLinks(counters.filter(row => draft[row.id]).map(row => {
        const previous = expected.current[row.id] ?? row.serviceIds;
        const desired = new Set(previous);
        for (const [id, checked] of Object.entries(draft[row.id])) {
          if (checked) desired.add(id); else desired.delete(id);
        }
        return { counterId: row.id, previous, desired: [...desired] };
      }));
      setDraft({});
      expected.current = {};
      setSaved(true);
    } catch (failure) {
      setError(failure);
      expected.current = {};
      reload();
    } finally {
      setBusy(false);
    }
  }

  return <section className="soft-card book-card">
    <h2>Associations entre guichets et prestations</h2>
    {(!counters.length || !services.length) && <p>Créez au moins un guichet et une prestation pour les associer.</p>}
    {counters.length > 0 && services.length > 0 && <div className="operations-table" tabIndex={0} aria-label="Grille des associations">
      <table><thead><tr><th scope="col">Guichet</th>{services.map(service => <th scope="col" key={service.id}>{service.name}</th>)}</tr></thead>
        <tbody>{counters.map(counter => <tr key={counter.id}><th scope="row">{counter.code} · {counter.name}</th>
          {services.map(service => <td key={service.id}><input type="checkbox"
            aria-label={counter.name + ' – ' + service.name} checked={selected(counter, service.id)} disabled={busy}
            onChange={event => toggle(counter, service.id, event.target.checked)} /></td>)}</tr>)}
        </tbody>
        <tfoot><tr><th scope="row">Guichets actifs associés</th>{services.map(service => <td key={service.id}>
          {counters.filter(counter => counter.active && selected(counter, service.id)).length}</td>)}</tr>
          <tr><th scope="row">Postes libres associés</th>{services.map(service => <td key={service.id}>{available
            ? counters.filter(counter => counter.active && !counter.maintenance && available.has(counter.id) && counter.serviceIds.includes(service.id)).length : '—'}</td>)}</tr>
        </tfoot>
      </table>
    </div>}
    <ErrorNote error={error} />
    {error != null && <p>Les choix sont conservés. Réessayez après l’actualisation.</p>}
    <p role="status">{saved ? 'Associations enregistrées.' : pending ? 'Modifications à enregistrer.' : ''}</p>
    <button className="btn-dark" onClick={() => void save()} disabled={!pending || busy}>{busy ? 'Enregistrement…' : 'Enregistrer'}</button>
  </section>;
}

import { useEffect, useState } from 'react';
import { ArrowRight, Check, CheckCircle2, Clock3, Repeat2, Ticket } from 'lucide-react';
import { api, type Counter, type CounterStation } from '../api';
import { formatTime, useT } from '../i18n';
import { useApi } from '../shared/use-api';
import { Button, ErrorNote, LockedBadge, Pill, lowestPlanWith } from '../shared/ui';
import { hasModule, useOrg } from './OrgSpace';

export function CounterPage() {
  const t = useT();
  const { sites } = useOrg();
  const data = useApi(async () => {
    const [stations, queues, services] = await Promise.all([
      api.counterStations(), Promise.all(sites.map(site => api.queues(site.id))).then(parts => parts.flat()), api.organizationServices(),
    ]);
    const names = new Map(services.map(service => [service.queueCode, service.name]));
    return { stations, queues: queues.map(queue => ({ ...queue, name: names.get(queue.publicCode ?? null) ?? queue.name })) };
  }, [sites]);
  const occupied = useApi(() => api.occupiedCounters(), []);
  useEffect(() => {
    const timer = window.setInterval(() => {
      if (document.visibilityState === 'visible') occupied.reload();
    }, 5000);
    return () => window.clearInterval(timer);
  }, [occupied.reload]);
  const [chosen, setChosen] = useState<string | null>(null);
  const [chosenStation, setChosenStation] = useState<string | null>(null);
  if (data.error) return <ErrorNote error={data.error} />;
  if (!data.data) return <p className="muted">{t('common.loading')}</p>;
  const { stations, queues } = data.data;
  const legacyQueues = new Set((occupied.data ?? []).filter(row => row.counterId === null).map(row => row.queueId));
  const legacy = chosenStation === '' && legacyQueues.size > 0;
  const station = legacy ? undefined : stations.find(row => row.id === chosenStation) ??
    stations.find(row => row.active && !row.maintenance && row.queueIds.length) ?? stations[0];
  const currentQueue = station ? occupied.data?.find(row => row.counterId === station.id)?.queueId : undefined;
  const compatible = queues.filter(queue => {
    const id = Number(queue.id);
    if (legacy) return legacyQueues.has(id);
    return !station || station.queueIds.includes(id) || currentQueue === id;
  });
  const queueId = compatible.find(queue => Number(queue.id) === currentQueue)?.id ??
    compatible.find(queue => queue.id === chosen)?.id ?? compatible[0]?.id;

  return <>
    <ErrorNote error={occupied.error} />
    {stations.length > 0 && <div className="counter-status soft-card">
      <label>{t('org.counter.station')} <select className="plain-select" value={station?.id ?? ''}
        onChange={event => { setChosenStation(event.target.value); setChosen(null); }}>
        {legacyQueues.size > 0 && <option value="">{t('org.counter.legacyCalls')}</option>}
        {stations.map(row => <option value={row.id} key={row.id}>{row.name} · {row.code}
          {row.maintenance ? ' · ' + t('org.resources.maintenance') : !row.active ? ' · ' + t('org.resources.inactive') : ''}
        </option>)}
      </select></label>
    </div>}
    {queueId ? <CounterBoard key={station?.id + ':' + queueId} queueId={queueId} station={station}
      queues={compatible} onChoose={setChosen} lockedQueue={currentQueue !== undefined} legacy={legacy} /> :
      <div className="soft-card empty-panel"><h2>{t(station ? 'org.counter.noStationQueue' : 'org.counter.noQueue')}</h2></div>}
  </>;
}

function CounterBoard({ queueId, station, queues, onChoose, lockedQueue, legacy }: {
  queueId: string; station?: CounterStation; queues: { id: string; name: string }[]; onChoose: (id: string) => void; lockedQueue: boolean; legacy: boolean;
}) {
  const t = useT();
  const { session, plans } = useOrg();
  const board = useApi(() => api.counter(queueId, station?.id), [queueId, station?.id]);
  useEffect(() => {
    const timer = window.setInterval(() => {
      if (document.visibilityState === 'visible') board.reload();
    }, 5000);
    return () => window.clearInterval(timer);
  }, [board.reload]);
  const [error, setError] = useState<unknown>(null);
  const [transferTo, setTransferTo] = useState('');
  const run = (action: Promise<Counter>) => { setError(null); action.catch(setError); };
  const c = board.data;
  if (board.error) return <ErrorNote error={board.error} />;
  if (!c) return <p className="muted">{t('common.loading')}</p>;
  const open = c.queue.open;
  const current = c.current;
  const next = c.waiting[0];
  const canTransfer = hasModule(session, 'TICKET_TRANSFER');
  const available = !legacy && (!station || (station.active && !station.maintenance));

  return (
    <>
      <div className="counter-status soft-card">
        <span className={`counter-light ${open ? 'opened' : ''}`} />
        <div><b>{station?.name ?? c.queue.counter}</b><small>{t(open ? 'org.counter.queueOpenHint' : 'org.counter.queueClosedHint')}</small></div>
        <div className="counter-actions">
          <select aria-label={t('org.counter.queue')} value={queueId} disabled={lockedQueue} onChange={e => onChoose(e.target.value)} className="plain-select">
            {queues.map(q => <option key={q.id} value={q.id}>{q.name}</option>)}
          </select>
          <Button kind={open ? 'light' : 'teal'} onClick={() => run(api.setQueueOpen(queueId, !open))}>{t(open ? 'org.counter.queueClose' : 'org.counter.queueOpen')}</Button>
        </div>
      </div>
      <ErrorNote error={error} />
      {!open && !current ? (
        <div className="empty-counter"><div className="counter-empty-icon"><Ticket size={26} /></div><h2>{t('org.counter.queueClosedHint')}</h2></div>
      ) : (
        <div className="counter-grid">
          <section className="current-customer soft-card">
            <div className="counter-section-head"><div><div className="label">{t('org.counter.servingEyebrow')}</div><h2>{t('org.counter.current')}</h2></div><span className="live-badge"><i /> {t('org.counter.live')}</span></div>
            {current ? (
              <div className="customer-current">
                <div className="customer-id"><small>{t('org.counter.ticketNumber')}</small><b>{current.code}</b></div>
                <div className="current-name"><span className="profile-avatar mini">{(current.customerName || '?').slice(0, 2).toUpperCase()}</span><span><b>{current.customerName || t('org.counter.anonymous')}</b><small>{current.queueName}</small></span><Pill>{t(current.status === 'IN_SERVICE' ? 'org.counter.inService' : 'org.counter.called')}</Pill></div>
                <div className="wait-info"><span><Clock3 size={15} /> {t('org.counter.calledAt', { time: current.calledAt ? formatTime(current.calledAt) : '—' })}</span></div>
                <div className="action-row">
                  {current.status === 'IN_SERVICE' ? session.user.role === 'AGENT' &&
                    <button className="outline-action" onClick={() => run(api.served(current.id))}><Check size={16} /> {t('org.counter.served')}</button> :
                    <>
                      {session.user.role === 'AGENT' &&
                        <Button kind="teal" onClick={() => run(api.startService(current.id))}>{t('org.counter.startService')}</Button>}
                      <button className="outline-action" onClick={() => run(api.noShow(current.id))}>{t('org.counter.noShow')}</button>
                    </>}
                </div>
                {current.status !== 'IN_SERVICE' && <div className="transfer-row" data-testid="transfer-row">
                  <Repeat2 size={16} />
                  <select aria-label={t('org.counter.transferTo')} value={transferTo} onChange={e => setTransferTo(e.target.value)} disabled={!canTransfer || !c.otherQueues.length} className="plain-select" data-testid="transfer-to">
                    <option value="">{t('org.counter.transferTo')}</option>
                    {c.otherQueues.map(q => <option key={q.id} value={q.id}>{q.name}</option>)}
                  </select>
                  {/* the button stays clickable when locked so the server's 403 can be seen */}
                  <button className="outline-action" disabled={canTransfer && !transferTo} onClick={() => { run(api.transferTicket(current.id, transferTo || c.otherQueues[0]?.id || queueId)); setTransferTo(''); }} data-testid="transfer">{t('org.counter.transfer')}</button>
                  {!canTransfer && <LockedBadge plan={lowestPlanWith('TICKET_TRANSFER', plans)} />}
                </div>}
              </div>
            ) : (
              <div className="counter-empty small-empty">
                <CheckCircle2 size={24} />
                <h3>{t('org.counter.nobody')}</h3>
                <p>{next ? t('org.counter.ready', { code: next.code }) : t('org.counter.noneWaiting')}</p>
                {next && <Button kind="teal" disabled={!available || !open} onClick={() => run(api.callNext(queueId, station?.id))}>{t('org.counter.call', { code: next.code })} <ArrowRight size={15} /></Button>}
              </div>
            )}
          </section>
          <section className="waiting-list soft-card">
            <div className="counter-section-head"><div><div className="label">{t('org.counter.waitingEyebrow')}</div><h2>{t('org.counter.waiting')} <span>{c.waiting.length}</span></h2></div></div>
            {c.waiting.length === 0 && <p className="muted">{t('org.counter.noneWaiting')}</p>}
            {c.waiting.map((w, i) => (
              <div className="wait-row" key={w.id}><span className="wait-index">{String(i + 1).padStart(2, '0')}</span><span className="wait-ticket">{w.code}</span><span className="wait-name">{w.customerName || t('org.counter.anonymous')}</span><span className="wait-time">{t('common.minutes', { n: w.estimatedWaitMinutes })}</span></div>
            ))}
          </section>
        </div>
      )}
    </>
  );
}

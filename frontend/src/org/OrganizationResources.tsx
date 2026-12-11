import { Link } from 'wouter';
import { useEffect, useRef, useState } from 'react';
import { api, type CounterDefinition, type ServiceDefinition, type WorkspaceAgent } from '../api';
import { useT } from '../i18n';
import { ConfirmDialog, ErrorNote, Modal, Pill } from '../shared/ui';
import { useApi } from '../shared/use-api';
import { useOrg } from './OrgSpace';

type Editor = { type: 'service'; row?: ServiceDefinition } | { type: 'counter'; row?: CounterDefinition } |
  { type: 'agent'; row: WorkspaceAgent };

export function OrganizationResourcesPage({ section }: { section: 'services' | 'counters' | 'agents' }) {
  const t = useT();
  const { sites, session } = useOrg();
  const resources = useApi(async () => {
    const [services, counters, agents, queues] = await Promise.all([
      api.organizationServices(), api.organizationCounters(), api.organizationAgents(),
      Promise.all(sites.map(site => api.queues(site.id))).then(parts => parts.flat()),
    ]);
    return { services, counters, agents, queues };
  }, [sites]);
  const [editor, setEditor] = useState<Editor | null>(null);
  const linkedId = new URLSearchParams(window.location.search).get('id') ??
    new URLSearchParams(window.location.search).get(section === 'services' ? 'serviceId' : 'counterId');
  const [deactivate, setDeactivate] = useState<{ type: 'service' | 'counter'; id: string } | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  // An active service without a queue is closed and unseen by citizens (for example, saved before
  // the organization had a site). The administrator's visit opens the missing queues, once.
  const repaired = useRef(false);
  useEffect(() => {
    if (repaired.current || session.user.role !== 'ORG_ADMIN' || session.user.readOnly || !resources.data) return;
    const missing = resources.data.services.filter(row => row.active && !row.queueCode);
    repaired.current = true;
    if (!missing.length) return;
    void (async () => {
      try { for (const service of missing) await api.ensureServiceQueue(service.id); }
      catch (failure) { setError(failure); }
      finally { resources.reload(); }
    })();
  }, [resources, session.user.role, session.user.readOnly]);

  function open(next: Editor) {
    setEditor(next);
    setError(null);
  }

  async function mutate(action: () => Promise<unknown>) {
    setBusy(true);
    setError(null);
    try {
      await action();
      setEditor(null);
      setDeactivate(null);
    } catch (failure) {
      setError(failure);
      setDeactivate(null);
    } finally {
      setBusy(false);
    }
  }

  async function save(data: FormData) {
    if (!editor) return;
    const field = (key: string) => String(data.get(key) ?? '').trim();
    const selected = (key: string) => data.getAll(key).map(String);
    const serviceIds = selected('services');
    if (editor.type === 'agent') {
      await mutate(() => api.assignOrganizationAgent(editor.row.id, { serviceIds, counterIds: selected('counters') }));
    } else if (editor.type === 'service') {
      await mutate(async () => {
        const saved = await api.saveOrganizationService(editor.row?.id ?? null, {
          code: field('code').toUpperCase(), name: field('name'), description: field('description'),
          prefix: field('prefix').toUpperCase(), durationMinutes: Number(field('duration')),
          appointmentEnabled: data.has('appointment'), walkInEnabled: data.has('walkin'), active: data.has('active'),
          queueCode: field('queueCode') || null,
        });
        setEditor(null);
        await api.saveResourceHours('services', saved.id, field('opensAt') || null, field('closesAt') || null);
        const changes = (resources.data?.counters ?? []).flatMap(counter => {
          const desired = counter.serviceIds.filter(id => id !== saved.id);
          if (selected('counters').includes(counter.id)) desired.push(saved.id);
          return counter.serviceIds.includes(saved.id) === desired.includes(saved.id) ? [] : [{ counterId: counter.id, previous: counter.serviceIds, desired }];
        });
        if (changes.length) await api.saveCounterLinks(changes);
        setEditor(null);
        // the server opens the queue, and the organization's first site when there is none yet
        if (saved.active && !saved.queueCode) await api.ensureServiceQueue(saved.id);
      });
    } else {
      await mutate(async () => {
        const saved = await api.saveOrganizationCounter(editor.row?.id ?? null,
          { code: field('code').toUpperCase(), name: field('name'), serviceIds, active: data.has('active'), maintenance: data.has('maintenance') });
        setEditor(null);
        await api.saveResourceHours('counters', saved.id, field('opensAt') || null, field('closesAt') || null);
        const unlinked = (resources.data?.services ?? []).filter(row => row.active && !row.queueCode && serviceIds.includes(row.id));
        for (const service of unlinked) await api.ensureServiceQueue(service.id);
      });
    }
  }

  if (!resources.data) return resources.error ? <><ErrorNote error={resources.error} /><button className="btn-light" onClick={resources.reload}>Réessayer</button></> : <p>{t('common.loading')}</p>;
  const { services, counters, agents, queues } = resources.data;
  const selectedServices = editor?.type === 'counter' ? editor.row?.serviceIds : editor?.type === 'agent' ? editor.row.assignments.serviceIds : [];
  const active = (enabled: boolean) => <Pill tone={enabled ? 'green' : 'gray'}>{t(enabled ? 'org.resources.active' : 'org.resources.inactive')}</Pill>;

  return <>
    {!editor && <ErrorNote error={error ?? resources.error} />}
    {section === 'services' && <section className="soft-card book-card">
      <h2>{t('org.resources.services')}</h2>
      <Link className="btn-light" href="/app/workspace?calendar=1">Gérer les créneaux de réservation</Link>
      <button className="btn-dark" onClick={() => open({ type: 'service' })}>{t('org.resources.addService')}</button>
      {services.map(row => <article className={'public-link-row' + (row.id === linkedId ? ' resource-highlight' : '')} key={row.id}>
        <h3>{row.name} <small>{row.code}</small></h3>
        {active(row.active)}
        {row.active && !row.queueCode && <button className="outline-action" disabled={busy} onClick={() => void mutate(() => api.ensureServiceQueue(row.id))}>{t('org.queues.create')}</button>}
        <button className="btn-light" onClick={() => open({ type: 'service', row })}>{t('org.sites.edit')}</button>
        {row.active && <button className="outline-action" onClick={() => setDeactivate({ type: 'service', id: row.id })}>{t('org.resources.disable')}</button>}
      </article>)}
    </section>}
    {section === 'counters' && <section className="soft-card book-card">
      <h2>{t('org.resources.counters')}</h2>
      <button className="btn-dark" onClick={() => open({ type: 'counter' })}>{t('org.resources.addCounter')}</button>
      {counters.map(row => <article className={'public-link-row' + (row.id === linkedId ? ' resource-highlight' : '')} key={row.id}>
        <div><h3>{row.name} <small>{row.code}</small></h3>
          <p>{services.filter(service => row.serviceIds.includes(service.id)).map(service => service.name).join(', ')}</p></div>
        {row.active && row.maintenance ? <Pill tone="amber">{t('org.resources.maintenance')}</Pill> : active(row.active)}
        <button className="btn-light" onClick={() => open({ type: 'counter', row })}>{t('org.sites.edit')}</button>
        {row.active && <button className="outline-action" onClick={() => setDeactivate({ type: 'counter', id: row.id })}>{t('org.resources.disable')}</button>}
      </article>)}
    </section>}
    {section === 'agents' && <section className="soft-card book-card">
      <h2>{t('org.resources.agents')}</h2>
      {agents.map(row => <article className={'public-link-row' + (row.id === linkedId ? ' resource-highlight' : '')} key={row.id}>
        <h3>{row.name}</h3>{active(row.active)}
        <button className="btn-light" onClick={() => open({ type: 'agent', row })}>{t('org.resources.assign')}</button>
      </article>)}
    </section>}
    {editor && <Modal eyebrow={t('org.nav.operations')} title={editor.row?.name ?? t(editor.type === 'service' ? 'org.resources.addService' : 'org.resources.addCounter')}
      onClose={() => setEditor(null)} onSubmit={save} submitLabel={t('common.save')} busy={busy} error={error}>
      {editor.type !== 'agent' && <>
        <label>{t('org.resources.code')}<input name="code" required maxLength={32} pattern="[A-Za-z0-9_\-]+" defaultValue={editor.row?.code} /></label>
        <label>{t('org.sites.name')}<input name="name" required maxLength={120} defaultValue={editor.row?.name} /></label>
        <label>Ouverture (facultatif)<input type="time" name="opensAt" defaultValue={editor.row?.opensAt ?? ''} /></label>
        <label>Fermeture (facultatif)<input type="time" name="closesAt" defaultValue={editor.row?.closesAt ?? ''} /></label>
        <label className="choice-inline"><input type="checkbox" name="active" defaultChecked={editor.row?.active ?? true} />{t('org.resources.active')}</label>
      </>}
      {editor.type === 'service' && <>
        <label>{t('org.resources.linkedQueue')}<select name="queueCode" defaultValue={editor.row?.queueCode ?? ''}>
          {!editor.row?.queueCode && <option value="">{t('org.resources.autoQueue')}</option>}
          {queues.filter(queue => queue.publicCode && !services.some(service => service.id !== editor.row?.id && service.queueCode === queue.publicCode)).map(queue => <option key={queue.id} value={queue.publicCode}>{queue.name}</option>)}
        </select></label>
        <label>{t('org.resources.description')}<textarea name="description" maxLength={1000} defaultValue={editor.row?.description} /></label>
        <label>{t('org.queues.prefix')}<input name="prefix" required maxLength={4} pattern="[A-Za-z0-9]+" defaultValue={editor.row?.prefix} /></label>
        <label>{t('org.resources.duration')}<input name="duration" type="number" required min={1} max={240} defaultValue={editor.row?.durationMinutes ?? 15} /></label>
        <label className="choice-inline"><input type="checkbox" name="appointment" defaultChecked={editor.row?.appointmentEnabled ?? true} />{t('org.resources.appointment')}</label>
        <label className="choice-inline"><input type="checkbox" name="walkin" defaultChecked={editor.row?.walkInEnabled ?? true} />{t('org.resources.walkin')}</label>
      </>}
      {editor.type === 'counter' && <label className="choice-inline">
        <input type="checkbox" name="maintenance" defaultChecked={editor.row?.maintenance} />{t('org.resources.maintenance')}
      </label>}
      {editor.type !== 'service' && <fieldset className="choice-list">
        <legend>{t('org.resources.services')}</legend>
        {services.map(row => <label className="choice-inline" key={row.id}>
          <input type="checkbox" name="services" value={row.id} defaultChecked={selectedServices?.includes(row.id)} />{row.name}
        </label>)}
      </fieldset>}
      {editor.type !== 'counter' && <fieldset className="choice-list">
        <legend>{t('org.resources.counters')}</legend>
        {counters.map(row => <label className="choice-inline" key={row.id}>
          <input type="checkbox" name="counters" value={row.id} defaultChecked={editor.type === 'agent' ? editor.row.assignments.counterIds.includes(row.id) : Boolean(editor.row && row.serviceIds.includes(editor.row.id))} />{row.name}
        </label>)}
      </fieldset>}
    </Modal>}
    {deactivate && <ConfirmDialog title={t('org.resources.disable')} message={t('org.resources.disableConfirm')}
      confirm={t('org.resources.disable')} onClose={() => setDeactivate(null)} onConfirm={() => {
        if (!busy) void mutate(() => deactivate.type === 'service' ? api.deactivateOrganizationService(deactivate.id) : api.deactivateOrganizationCounter(deactivate.id));
      }} />}
  </>;
}

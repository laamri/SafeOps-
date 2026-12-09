import { useState } from 'react';
import { Link } from 'wouter';
import { Clock3, ExternalLink, List, Plus, Users } from 'lucide-react';
import { api, type Queue, type QueueInput } from '../api';
import { useT } from '../i18n';
import { useApi } from '../shared/use-api';
import { ConfirmDialog, ErrorNote, Modal, Pill, QueueQrCode } from '../shared/ui';
import { PageTools, useOrg } from './OrgSpace';

export function QueuesPage() {
  const t = useT();
  const { sites, session, workspace } = useOrg();
  const canConfigure = session.user.role === 'ORG_ADMIN';
  const queues = useApi(async () => (await Promise.all(sites.map(site => api.queues(site.id)))).flat(), [sites]);
  const services = useApi(() => api.organizationServices(), []);
  const [editing, setEditing] = useState<Queue | 'new' | null>(null);
  const [toDelete, setToDelete] = useState<Queue | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [formError, setFormError] = useState<unknown>(null);
  const current = editing && editing !== 'new' ? editing : null;

  const save = (data: FormData) => {
    const input: QueueInput = { name: String(data.get('name') ?? ''), prefix: String(data.get('prefix') ?? '').toUpperCase(), counter: current?.counter ?? '—', avgServiceMinutes: Number(data.get('minutes')) };
    setBusy(true); setFormError(null);
    const action = current ? api.updateQueue(current.id, input) : api.ensureServiceQueue(String(data.get('serviceId') ?? ''));
    action.then(() => setEditing(null)).catch(setFormError).finally(() => setBusy(false));
  };
  const remove = () => { const q = toDelete; setToDelete(null); if (q) api.deleteQueue(q.id).catch(setError); };

  return (
    <>
      <ErrorNote error={error ?? queues.error ?? services.error} />
      <PageTools>
        <div className="filter-date"><List size={15} /> {workspace?.name ?? session.org.name}</div>
        {canConfigure && <button className="btn-teal" onClick={() => { setFormError(null); setEditing('new'); }}><Plus size={16} /> {t('org.queues.create')}</button>}
      </PageTools>
      <div className="sites-grid">
        {(queues.data ?? []).map(q => {
          const service = services.data?.find(row => row.queueCode === q.publicCode);
          return (
          <article className="queue-admin-card soft-card" key={q.id}>
            <div className="queue-admin-head">{q.publicCode && <QueueQrCode code={q.publicCode} />}<Pill tone={q.open ? 'green' : 'amber'}>{t(q.open ? 'org.queues.open' : 'org.queues.closed')}</Pill></div>
            <h2>{service?.name ?? q.name}</h2>
            <p>{t('org.queues.prefixLine', { prefix: service?.prefix ?? q.prefix })}</p>
            <div className="queue-admin-foot"><span><Users size={15} /> {t('org.queues.waiting', { n: q.waiting })}</span><span><Clock3 size={15} /> {t('common.minutes', { n: q.estimatedWaitMinutes })}</span></div>
            {q.publicCode && <Link href={`/queue/${q.publicCode}`} className="text-link public-url"><ExternalLink size={14} /> /queue/{q.publicCode}</Link>}
            <div className="drawer-actions">
              <button className="outline-action" onClick={() => api.setQueueOpen(q.id, !q.open).catch(setError)}>{t(q.open ? 'org.counter.queueClose' : 'org.counter.queueOpen')}</button>
              {service ? canConfigure && <Link className="text-link" href="/app/operations/services">{t('org.queues.configureServices')}</Link> :
                <><button className="text-link" onClick={() => { setFormError(null); setEditing(q); }}>{t('common.edit')}</button>
                  <button className="outline-action" onClick={() => setToDelete(q)}>{t('common.delete')}</button></>}
            </div>
          </article>
        ); })}
      </div>
      {editing && (
        <Modal eyebrow={t('org.queues.eyebrow')} title={current ? t('org.queues.editTitle', { name: current.name }) : t('org.queues.create')} onClose={() => setEditing(null)} onSubmit={save} submitLabel={t('common.save')} busy={busy} error={formError}>
          {current ? <>
          <label>{t('org.queues.name')}<input required name="name" defaultValue={current.name} /></label>
          <label>{t('org.queues.prefix')}<input required name="prefix" pattern="[A-Za-z0-9]{1,4}" defaultValue={current?.prefix ?? ''} /></label>
          <label>{t('org.queues.minutes')}<input required name="minutes" type="number" min={1} max={240} defaultValue={current?.avgServiceMinutes ?? 5} /></label>
          </> : <label>{t('org.queues.chooseService')}<select name="serviceId" required defaultValue="">
            <option value="">{t('org.queues.chooseService')}</option>
            {(services.data ?? []).filter(row => row.active && !row.queueCode).map(row =>
              <option value={row.id} key={row.id}>{row.name}</option>)}
          </select><Link className="text-link" href="/app/operations/services">{t('org.queues.configureServices')}</Link></label>}
        </Modal>
      )}
      {toDelete && <ConfirmDialog title={t('org.queues.deleteTitle')} message={t('org.queues.deleteText', { name: toDelete.name })} confirm={t('common.delete')} onClose={() => setToDelete(null)} onConfirm={remove} />}
    </>
  );
}

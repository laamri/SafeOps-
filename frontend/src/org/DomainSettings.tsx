import { useState } from 'react';
import { api } from '../api';
import { ErrorNote } from '../shared/ui';
import { useApi } from '../shared/use-api';

const labels: Record<string,string> = { NONE: 'Aucun', PENDING: 'En attente du DNS', VERIFIED: 'DNS vérifié · activation HTTPS en attente', ACTIVE: 'Actif' };

/** The organization's own address, <handle>.<domain>: where its citizens see its services and book. */
function AddressSettings() {
  const address = useApi(api.workspaceAddress, []);
  const [busy,setBusy]=useState(false);
  const [error,setError]=useState<unknown>(null);
  return <form className="booking-form" data-testid="workspace-address" onSubmit={event => {
    event.preventDefault();
    const handle=String(new FormData(event.currentTarget).get('handle') ?? '').trim().toLowerCase();
    setBusy(true); setError(null);
    void api.saveWorkspaceAddress(handle).then(address.reload, setError).finally(()=>setBusy(false));
  }}>
    {address.data?.url && <p>Adresse de vos usagers : <a href={address.data.url} target="_blank" rel="noreferrer">{address.data.url}</a></p>}
    <label>Identifiant de l’adresse
      <input name="handle" type="text" required minLength={3} maxLength={40} pattern="[a-z0-9][a-z0-9\-]{1,38}[a-z0-9]"
        key={address.data?.handle} defaultValue={address.data?.handle ?? ''} />
    </label>
    <p className="muted">Lettres minuscules, chiffres et tirets. Changer l’identifiant change l’adresse : l’ancienne cesse de fonctionner.</p>
    <ErrorNote error={error ?? address.error} />
    <button className="btn-light" disabled={busy}>Enregistrer l’adresse</button>
  </form>;
}

export function DomainSettings({ slug }: { slug: string }) {
  const state = useApi(api.tenantDomain, []);
  const [busy,setBusy]=useState(false);
  const [error,setError]=useState<unknown>(null);
  const [copied,setCopied]=useState(false);
  const run=async (action: () => Promise<unknown>) => {
    if (busy) return;
    setBusy(true); setError(null);
    try { await action(); } catch (failure) { setError(failure); } finally { setBusy(false); }
  };
  return <section className="booking-form">
    <h2>Adresse publique</h2>
    <AddressSettings />
    <a href={'/o/'+encodeURIComponent(slug)}>Page publique de l’organisation</a>
    {state.data && <p role="status">{labels[state.data.state]}</p>}
    <ErrorNote error={error ?? state.error} />
    <form className="booking-form" onSubmit={event => {
      event.preventDefault();
      const host=String(new FormData(event.currentTarget).get('host') ?? '');
      void run(()=>api.saveTenantDomain(host));
    }}>
      <label>Domaine personnalisé<input name="host" type="text" placeholder="rendezvous.exemple.fr" required key={state.data?.host} defaultValue={state.data?.host ?? ''} /></label>
      <button className="btn-light" disabled={busy || state.data?.state==='ACTIVE'}>Enregistrer</button>
    </form>
    {state.data?.host && <>
      {state.data.state!=='ACTIVE' && <>
        <p>Enregistrement TXT <code>{state.data.dnsName}</code></p>
        <p>Valeur <code>{state.data.dnsValue}</code></p>
        <button className="btn-light" onClick={() => {
          const value=state.data?.dnsValue;
          if (value && navigator.clipboard) void navigator.clipboard.writeText(value).then(()=>setCopied(true),setError);
        }}>{copied ? 'Valeur copiée' : 'Copier la valeur TXT'}</button>
        <button className="btn-light" disabled={busy} onClick={()=>void run(api.verifyTenantDomain)}>Vérifier le DNS</button>
      </>}
      <button className="btn-light" disabled={busy} onClick={()=>void run(api.removeTenantDomain)}>Retirer le domaine</button>
    </>}
  </section>;
}

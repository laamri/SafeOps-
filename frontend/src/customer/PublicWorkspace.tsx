import { Link } from 'wouter';
import { api } from '../api';
import { accessToken } from '../auth';
import { useT } from '../i18n';
import { useApi } from '../shared/use-api';
import { ErrorNote } from '../shared/ui';
import { CitizenNavigation } from './CitizenDirectory';
import { CustomerShell } from './CustomerPages';

export function PublicWorkspacePage({ slug }: { slug: string }) {
  const t = useT();
  const proof = new URLSearchParams(window.location.search).get('proof');
  const result = useApi(async () => {
    const profile = await api.publicWorkspace(slug);
    if (/^org-[a-f0-9-]{36}$/.test(slug)) sessionStorage.setItem('tiko.citizen-tenant', slug.slice(4));
    return { profile, queues: await api.publicWorkspaceQueues(slug) };
  }, [slug]);
  // an existing session (no password asked): a signed-in citizen is not invited to sign in again
  const session = useApi(accessToken, []);

  return <CustomerShell demo={false} color={result.data?.profile.color} organization={result.data?.profile}>
    <CitizenNavigation current={proof ? 'arrival' : 'services'} />
    <ErrorNote error={result.error} />
    {result.loading && <p>{t('common.loading')}</p>}
    {result.data && <section className="soft-card book-card">
      <header>
        <h1>{result.data.profile.name}</h1>
        <Link className="btn-light" href={'/citizen?organization=' + encodeURIComponent(slug)} data-testid="my-space">{session.data ? 'Mon espace' : 'Mon espace · Se connecter'}</Link>
        {result.data.profile.address && <p>{result.data.profile.address}</p>}
        {[result.data.profile.contactPhone, result.data.profile.contactEmail].filter(Boolean).map(contact => <p key={contact}>{contact}</p>)}
        <p>{t('org.sites.hours', { from: result.data.profile.opensAt, to: result.data.profile.closesAt })}</p>
      </header>
      <h2>{t('customer.workspace.services')}</h2>
      {result.data.queues.length === 0 && <p>{t('customer.workspace.noServices')}</p>}
      {result.data.queues.map(queue => <div className="public-link-row" key={queue.code}>
        <h3>{queue.name}</h3>
        {queue.open && <Link href={(proof ? '/citizen/take/' : '/queue/') + encodeURIComponent(queue.code) + (proof ? '?proof=' + encodeURIComponent(proof) + '&organization=' + encodeURIComponent(slug) : '')} className="btn-light">{t('customer.queue.take')}</Link>}
        {queue.appointmentEnabled !== false && <Link href={'/citizen/book/' + encodeURIComponent(queue.code) + '?organization=' + encodeURIComponent(slug)} className="btn-dark">{t('customer.queue.book')}</Link>}
      </div>)}
    </section>}
  </CustomerShell>;
}

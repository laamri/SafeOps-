/**
 * Support access, from the provider's side. A SUPER_ADMIN or SUPPORT member chooses, in the platform
 * console, an organization whose ORG_ADMIN granted support access; this tab then asks the gateway for
 * that organization (X-Tiko-Organization) on the organization-space pages only. The server decides:
 * without an active grant the provider gets no organization at all, with one it acts as SUPPORT
 * (read-only everywhere), and every request is written to that organization's audit log.
 *
 * Kept in this tab only (sessionStorage): closing the tab ends it.
 */
const KEY = 'tiko-support-organization';

export type SupportOrganization = { id: string; name: string };

export function supportOrganization(): SupportOrganization | null {
  try {
    const value = JSON.parse(sessionStorage.getItem(KEY) ?? 'null') as SupportOrganization | null;
    return value && typeof value.id === 'string' ? value : null;
  } catch {
    return null;
  }
}

export function openAsSupport(organization: SupportOrganization) {
  try {
    sessionStorage.setItem(KEY, JSON.stringify(organization));
  } catch { /* private mode: support access cannot be opened in this tab */ }
}

export function leaveSupport() {
  try {
    sessionStorage.removeItem(KEY);
  } catch { /* nothing kept */ }
}

/** The header for this request: only on the organization space (/app), never on the console's own calls. */
export function supportHeader(pathname: string): Record<string, string> {
  const chosen = supportOrganization();
  return chosen && pathname.startsWith('/app') ? { 'X-Tiko-Organization': chosen.id } : {};
}

/**
 * Staff sign-in with Keycloak (one realm "tiko", public client "frontend", Authorization Code +
 * PKCE S256). Keycloak only says WHO the user is; the organization, role and sites come from the
 * platform database through the api-gateway (GET /api/platform/me).
 *
 * Keycloak is started lazily, the first time a call needs a token: public pages (landing, signup
 * before login, customer pages) never talk to it.
 */
import Keycloak from 'keycloak-js';

const keycloak = new Keycloak({
  url: import.meta.env.VITE_KEYCLOAK_URL ?? 'http://localhost:8080',
  realm: import.meta.env.VITE_KEYCLOAK_REALM ?? 'tiko',
  clientId: import.meta.env.VITE_KEYCLOAK_CLIENT_ID ?? 'frontend',
});

let started: Promise<boolean> | null = null;

/** keycloak-js must be initialized once, before any other call (login included). */
function init(onLoad: 'check-sso' | undefined): Promise<boolean> {
  started ??= keycloak.init({ onLoad, silentCheckSsoRedirectUri: window.location.origin + '/auth/return', silentCheckSsoFallback: false, pkceMethod: 'S256', checkLoginIframe: false }).catch(() => false);
  return started;
}

/** Picks up an existing Keycloak session (or the answer of a login redirect). Never asks for a password. */
export const startAuth = () => init('check-sso');

/** A fresh access token, or null when nobody is signed in (or Keycloak cannot be reached). */
export async function accessToken(): Promise<string | null> {
  if (!(await startAuth())) return null;
  try {
    await keycloak.updateToken(30);
  } catch {
    return null;
  }
  return keycloak.token ?? null;
}

/** Sends the user to the Keycloak sign-in page, then back to `path`. */
function internalRedirect(path: string) {
  const target = new URL(path, window.location.origin);
  if (target.origin !== window.location.origin || !/^\/(app|citizen|join|platform|signup|access)(\/|$)/.test(target.pathname)) return window.location.origin + '/auth/return';
  // localStorage, not sessionStorage: the e-mail verification link opens in another tab
  localStorage.setItem('tiko.auth-return', JSON.stringify({ path: target.pathname + target.search + target.hash, expires: Date.now() + 30 * 60_000 }));
  return window.location.origin + '/auth/return';
}

export function login(path: string) {
  // no check-sso round trip first: the user asked to sign in, go straight to the sign-in page
  void init(undefined).then(() => keycloak.login({ redirectUri: internalRedirect(path) }));
}

/**
 * Signs out, then opens the sign-in form, then comes back to `path`: Keycloak's prompt=login would
 * only ask the signed-in account's password again, without a way to change the account.
 */
export function switchAccount(path: string, create = false) {
  const back = internalRedirect(path);
  localStorage.setItem('tiko.switch-account', JSON.stringify({ until: Date.now() + 10 * 60_000, create }));
  void init(undefined).then(() => keycloak.logout({ redirectUri: back }));
}

/**
 * Once, right after the sign-out of switchAccount: 'login' (sign-in form) or 'create' (a new
 * account, for a person who has none yet); null otherwise.
 */
export function switchingAccount(): 'login' | 'create' | null {
  const saved = localStorage.getItem('tiko.switch-account');
  localStorage.removeItem('tiko.switch-account');
  try {
    const { until, create } = JSON.parse(saved ?? 'null') as { until: number; create: boolean };
    return until > Date.now() ? (create ? 'create' : 'login') : null;
  } catch { return null; }
}

export function registerCitizen(path: string) {
  void init(undefined).then(() => keycloak.register({ redirectUri: internalRedirect(path) }));
}

export function resumeDestination() {
  const next = localStorage.getItem('tiko.auth-return');
  localStorage.removeItem('tiko.auth-return');
  if (next) try {
    const saved = JSON.parse(next) as { path: string; expires: number };
    if (saved.expires > Date.now() && /^\/(app|citizen|join|platform|signup|access)(\/|\?|$)/.test(saved.path)) return saved.path;
  } catch { /* An invalid session resumes at the portal. */ }
  return '/access';
}

export function logout() {
  sessionStorage.removeItem('tiko.staff-tenant');
  sessionStorage.removeItem('tiko.citizen-tenant');
  void init(undefined).then(() => keycloak.logout({ redirectUri: window.location.origin + '/' }));
}

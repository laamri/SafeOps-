/**
 * The one place that talks HTTP to the api-gateway. Same origin (/api, proxied by nginx or Vite),
 * so the browser needs no CORS. Errors become an ApiError with the server's stable code.
 */
import { ApiError, ERROR_CODES, type ErrorCode } from './api';
import { accessToken } from './auth';

const BASE = import.meta.env.VITE_API_BASE_URL ?? '';

const listeners = new Set<() => void>();

/** The data hooks listen here: every successful write tells them to reload. */
export function onServerChange(listener: () => void) {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}

export function serverChanged() {
  listeners.forEach(listener => listener());
}

/** text: the answer is returned as text (a CSV export), not parsed as JSON. */
type Options = { notify?: boolean; auth?: boolean; headers?: Record<string, string>; text?: boolean };

export async function http<T>(method: 'GET' | 'POST' | 'PUT' | 'DELETE', path: string, body?: unknown, options: Options = {}): Promise<T> {
  const headers: Record<string, string> = { Accept: options.text ? 'text/csv, application/json' : 'application/json', ...options.headers };
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (options.auth !== false) {
    const selected = sessionStorage.getItem(path.startsWith('/api/citizen/') ? 'tiko.citizen-tenant' : 'tiko.staff-tenant');
    if (selected && !headers['X-Tiko-Organization']) headers['X-Tiko-Organization'] = selected;
    const token = await accessToken();
    if (!token) throw new ApiError(401, 'UNAUTHENTICATED');
    headers.Authorization = `Bearer ${token}`;
  }
  let response: Response;
  try {
    response = await fetch(BASE + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  } catch {
    throw new ApiError(503, 'SERVICE_UNAVAILABLE');
  }
  if (!response.ok) {
    let code: unknown;
    try {
      code = ((await response.json()) as { code?: unknown }).code;
    } catch {
      code = undefined;
    }
    throw new ApiError(response.status, toErrorCode(response.status, code));
  }
  if (method !== 'GET' && options.notify !== false) serverChanged();
  const text = response.status === 204 ? '' : await response.text();
  if (options.text) return text as T;
  return (text ? JSON.parse(text) : undefined) as T;
}

/** The server's code when the screens know it, otherwise a generic one from the HTTP status. */
export function toErrorCode(status: number, code: unknown): ErrorCode {
  if (typeof code === 'string' && (ERROR_CODES as readonly string[]).includes(code)) return code as ErrorCode;
  if (status === 401) return 'UNAUTHENTICATED';
  if (status === 403) return 'FORBIDDEN';
  if (status === 404) return 'NOT_FOUND';
  if (status === 409) return 'CONFLICT';
  if (status >= 500) return 'SERVICE_UNAVAILABLE';
  return 'INVALID';
}

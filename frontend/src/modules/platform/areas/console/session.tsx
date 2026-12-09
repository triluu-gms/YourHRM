import type { ReactNode } from 'react';
import { queryOptions, useSuspenseQuery, type QueryClient } from '@tanstack/react-query';
import { redirect } from '@tanstack/react-router';
import { API_BASE, ApiProblem, buildQuery, type ProblemDetail, type RequestOptions, type UUID } from '@/shared/api';

/**
 * Operator session of the back-office (BR-SAAS-033, US-SAAS-013), separate from the tenant session: the BFF keeps the
 * operator-realm token under its own cookie and answers `/bff/platform/*`. There is no `/me` for operators; the BFF
 * reads name and realm roles (`realm_access.roles`) from the token. The backend stays authoritative for every call.
 */
export interface PlatformSession {
  authenticated: boolean;
  username?: string | null;
  name?: string | null;
  operatorId?: UUID | null;
  roles: string[];
}

export const platformSessionKey = ['platform', 'session'] as const;

async function readSession(): Promise<PlatformSession> {
  const res = await fetch('/bff/platform/session', { credentials: 'same-origin' });
  if (!res.ok) return { authenticated: false, roles: [] };
  const body = (await res.json()) as Partial<PlatformSession>;
  return { ...body, authenticated: !!body.authenticated, roles: Array.isArray(body.roles) ? body.roles : [] };
}

export const platformSessionQueryOptions = () =>
  queryOptions({ queryKey: platformSessionKey, queryFn: readSession, staleTime: 5 * 60_000 });

export async function platformLogin(username: string, password: string): Promise<PlatformSession> {
  const res = await fetch('/bff/platform/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    credentials: 'same-origin',
    body: JSON.stringify({ username, password }),
  });
  if (!res.ok) {
    const problem = (await res.json().catch(() => ({}))) as { detail?: string; code?: string };
    throw Object.assign(new Error(problem.detail ?? `HTTP ${res.status}`), { code: problem.code ?? 'login-failed' });
  }
  return (await res.json()) as PlatformSession;
}

export async function platformLogout(): Promise<void> {
  await fetch('/bff/platform/logout', { method: 'POST', credentials: 'same-origin' });
}

export function redirectToOperatorIdp(returnTo: string) {
  window.location.assign(`/bff/platform/login?redirect=${encodeURIComponent(returnTo)}`);
}

// ------------------------------------------------------------------------------------------------ roles

export function hasPlatformRole(session: PlatformSession | undefined, ...roles: string[]): boolean {
  if (!session?.authenticated) return false;
  if (roles.length === 0) return true;
  return roles.some((r) => session.roles.includes(r));
}

/** The signed-in operator (the console shell guarantees one before any page renders). */
export function usePlatformOperator(): PlatformSession {
  return useSuspenseQuery(platformSessionQueryOptions()).data;
}

export function usePlatformRole(...roles: string[]): boolean {
  return hasPlatformRole(usePlatformOperator(), ...roles);
}

/** Renders children only for an operator holding one of the roles (buttons, tabs, columns). */
export function PlatformRoleGate({
  anyOf,
  children,
  fallback = null,
}: {
  anyOf: string | readonly string[];
  children: ReactNode;
  fallback?: ReactNode;
}) {
  const allowed = usePlatformRole(...(typeof anyOf === 'string' ? [anyOf] : anyOf));
  return <>{allowed ? children : fallback}</>;
}

export const PLATFORM_LOGIN_PATH = '/platform/login';

/** `beforeLoad` of the console shell: an operator session or the console's own login page. */
export async function requirePlatformSession(
  context: { queryClient: QueryClient },
  href: string,
): Promise<{ operator: PlatformSession }> {
  const operator = await context.queryClient.ensureQueryData(platformSessionQueryOptions());
  if (!operator.authenticated) {
    context.queryClient.removeQueries({ queryKey: platformSessionKey });
    throw redirect({ to: PLATFORM_LOGIN_PATH, search: { redirect: href } });
  }
  return { operator };
}

/** `beforeLoad` helper for a console route that needs one of the operator roles. */
export function requirePlatformRole(...roles: string[]) {
  return ({ context }: { context: { operator?: PlatformSession } }) => {
    if (!hasPlatformRole(context.operator, ...roles)) {
      throw redirect({ to: '/platform/forbidden', search: { roles: roles.join(',') } });
    }
  };
}

// ------------------------------------------------------------------------------------------------ http

/** Told about a 401 of a back-office call (operator session expired): the console shell sends to its login page. */
const unauthenticatedListeners = new Set<() => void>();
export function onPlatformUnauthenticated(listener: () => void): () => void {
  unauthenticatedListeners.add(listener);
  return () => unauthenticatedListeners.delete(listener);
}

/**
 * Same contract as the shared `http` client (JSON, RFC 9457 problems as {@link ApiProblem}), but a 401 goes to the
 * console's login page instead of the tenant one: the shared client's listener would send an operator to `/login`.
 */
async function request<T>(method: string, path: string, options: RequestOptions = {}): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json, application/problem+json', ...options.headers };
  let body: BodyInit | undefined;
  if (options.body instanceof FormData) {
    body = options.body; // multipart: the browser sets the boundary
  } else if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(options.body);
  }
  if (options.idempotencyKey) headers['Idempotency-Key'] = options.idempotencyKey;
  const url = (path.startsWith('/api') ? path : `${API_BASE}${path}`) + buildQuery(options.params);
  const response = await fetch(url, { method, headers, body, credentials: 'same-origin', signal: options.signal });
  if (!response.ok) throw await toProblem(response);
  if (response.status === 204 || response.headers.get('content-length') === '0') return undefined as T;
  const text = await response.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

async function toProblem(response: Response): Promise<ApiProblem> {
  let problem: ProblemDetail;
  try {
    const parsed = (await response.json()) as Partial<ProblemDetail>;
    problem = { status: response.status, code: parsed.code ?? `http-${response.status}`, ...parsed } as ProblemDetail;
  } catch {
    problem = { status: response.status, code: `http-${response.status}`, title: response.statusText };
  }
  if (response.status === 401) unauthenticatedListeners.forEach((l) => l());
  return new ApiProblem(problem);
}

export const platformHttp = {
  get: <T,>(path: string, options?: RequestOptions) => request<T>('GET', path, options),
  post: <T,>(path: string, body?: unknown, options?: RequestOptions) => request<T>('POST', path, { ...options, body }),
  put: <T,>(path: string, body?: unknown, options?: RequestOptions) => request<T>('PUT', path, { ...options, body }),
  delete: <T = void,>(path: string, options?: RequestOptions) => request<T>('DELETE', path, options),
  /** Binary download (templates, exports): the Blob and the suggested file name; a 401 goes to the console login. */
  download: async (path: string, options?: RequestOptions): Promise<{ blob: Blob; fileName?: string }> => {
    const url = (path.startsWith('/api') ? path : `${API_BASE}${path}`) + buildQuery(options?.params);
    const response = await fetch(url, { credentials: 'same-origin', signal: options?.signal });
    if (!response.ok) throw await toProblem(response);
    const disposition = response.headers.get('content-disposition') ?? '';
    const match = /filename\*=UTF-8''([^;]+)|filename="?([^";]+)"?/i.exec(disposition);
    const raw = match?.[1] ?? match?.[2];
    return { blob: await response.blob(), fileName: raw ? decodeURIComponent(raw) : undefined };
  },
};

/** Browser session with the BFF (ADR-0014). Same contract for hrm-bff and the dev stand-in. */
export interface BffSession {
  authenticated: boolean;
  username?: string | null;
  /** Identity realm of the session: the shared realm or a DEDICATED tenant's own `yhrm-t-<slug>` (SP-8 c). */
  realm?: string | null;
}

export async function bffSession(): Promise<BffSession> {
  const res = await fetch('/bff/session', { credentials: 'same-origin' });
  if (!res.ok) return { authenticated: false };
  return (await res.json()) as BffSession;
}

/** `realm`: a DEDICATED tenant's own identity realm (`yhrm-t-<slug>`); omitted = the shared realm. */
export async function bffLogin(username: string, password: string, realm?: string | null): Promise<BffSession> {
  const res = await fetch('/bff/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    credentials: 'same-origin',
    body: JSON.stringify(realm ? { username, password, realm } : { username, password }),
  });
  if (!res.ok) {
    const problem = (await res.json().catch(() => ({}))) as { detail?: string; code?: string };
    throw Object.assign(new Error(problem.detail ?? `HTTP ${res.status}`), { code: problem.code ?? 'login-failed' });
  }
  return (await res.json()) as BffSession;
}

export async function bffLogout(): Promise<void> {
  await fetch('/bff/logout', { method: 'POST', credentials: 'same-origin' });
}

/** Real BFF: redirect-based Authorization Code + PKCE; dev: the SPA login form. */
export const loginMode: 'form' | 'redirect' = import.meta.env.VITE_BFF_LOGIN_MODE === 'redirect' ? 'redirect' : 'form';

export function redirectToIdpLogin(returnTo: string, realm?: string | null) {
  const q = new URLSearchParams({ redirect: returnTo });
  if (realm) q.set('realm', realm);
  window.location.assign(`/bff/login?${q.toString()}`);
}

/**
 * What Keycloak must do on a redirect login through the BFF (`GET /bff/login`, ADR-0005 §4):
 * - `acr: 'step-up'`: ask for the second factor again; the new token carries `acr`=step-up and a fresh `auth_time`
 *   (403 `step-up-required` on bank files, MFA reset, ESS bank account…);
 * - `kcAction`: a Keycloak required action, e.g. `UPDATE_PASSWORD`, `CONFIGURE_TOTP` (credentials never pass the SPA);
 * - `loginHint`: pre-filled user, e.g. a former employee's personal e-mail for the e-mail one-time code (US-SAAS-027);
 * - `organization`: the tenant (Keycloak Organization alias = tenant slug) to sign in to, for a person whose accounts
 *   in several tenants are linked (tenant switcher, BR-SAAS-044).
 */
export interface IdpRedirect {
  acr?: 'step-up';
  kcAction?: string;
  loginHint?: string;
  organization?: string;
}

/** The BFF URL of a redirect login that comes back to `returnTo`. */
export function idpLoginUrl(returnTo: string, ask: IdpRedirect = {}): string {
  const q = new URLSearchParams({ redirect: returnTo });
  if (ask.acr) q.set('acr_values', ask.acr);
  if (ask.kcAction) q.set('kc_action', ask.kcAction);
  if (ask.loginHint) q.set('login_hint', ask.loginHint);
  if (ask.organization) q.set('organization', ask.organization);
  return `/bff/login?${q.toString()}`;
}

/** Leaves the SPA for a redirect login (step-up, Keycloak action, login hint) and comes back to `returnTo`. */
export function reauthenticate(returnTo: string, ask: IdpRedirect = {}) {
  window.location.assign(idpLoginUrl(returnTo, ask));
}

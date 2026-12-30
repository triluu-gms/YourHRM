import type { IncomingMessage, ServerResponse } from 'node:http';
import { createHash, randomBytes } from 'node:crypto';
import type { Plugin } from 'vite';

/**
 * Development stand-in for hrm-bff (ADR-0014): the browser never sees a token.
 *
 * Tenant session (realm `yourhrm`, or the own realm `yhrm-t-<slug>` of a DEDICATED tenant, SP-8 decision c; cookie
 * `yhrm_sid`):
 * - `GET  /bff/session`  → `{ authenticated, username, realm }`
 * - `POST /bff/login`    → `{ username, password, realm? }`; Resource Owner Password grant against Keycloak
 *                          (or any credentials when `staticToken` is configured); sets the HttpOnly cookie.
 *                          `realm` = a dedicated tenant realm (`yhrm-t-…`, same Keycloak and client id); omitted =
 *                          the shared realm. `GET /bff/login?realm=…` likewise. A step-up or Keycloak action goes to
 *                          the realm of the current session.
 * - `POST /bff/logout`   → drops the server-side session
 * - `GET  /bff/login?redirect=…&acr_values=step-up|kc_action=…|login_hint=…` → Keycloak (authorization code +
 *                          PKCE) for a step-up, a Keycloak action or the former-employee e-mail sign-in; without
 *                          those parameters (or with a static token) → the SPA login form
 * - `GET  /bff/callback`  → code exchange, new session cookie, back to `redirect`
 * - `/api/**`            → proxied to the backend with `Authorization: Bearer <token of the session>`
 *
 * Operator session (BR-SAAS-033, US-SAAS-013: operator realm `yourhrm-ops`, cookie `yhrm_ops_sid`), fully separate:
 * - `GET  /bff/platform/session` → `{ authenticated, username, name, operatorId, roles }` (roles = the token's
 *                                  `realm_access.roles`; the console has no `/me`)
 * - `POST /bff/platform/login`   → same contract as `/bff/login`, against the operator realm
 * - `POST /bff/platform/logout`
 * - `/api/v1/platform/**`        → proxied with the OPERATOR token only, never the tenant one (401 without an
 *                                  operator session even when a tenant session exists)
 *
 * Sessions live in memory of the dev server only. Not for production.
 */
export interface KeycloakClient {
  issuer: string;
  clientId: string;
  clientSecret?: string;
}

export interface DevBffOptions {
  apiTarget: string;
  keycloak: KeycloakClient;
  staticToken?: string;
  /** Operator realm of the back-office (`/platform/**`). */
  platform?: { keycloak: KeycloakClient; staticToken?: string };
  /**
   * Token of the tenant's career-site service account (`rec.career_site.serve`, D-rec-dev1-14) attached to anonymous
   * calls of the public career site (`/api/v1/recruitment/career-site/**`); without it the visitor needs a tenant
   * session (HR preview). P2C (Dev5).
   */
  careerSiteToken?: string;
}

interface Session {
  username: string;
  /** Realm (issuer and client) the session's tokens come from; refreshes and step-ups go there. */
  client: KeycloakClient;
  accessToken: string;
  refreshToken?: string;
  expiresAt: number;
}

const TENANT_COOKIE = 'yhrm_sid';
const OPERATOR_COOKIE = 'yhrm_ops_sid';
const PLATFORM_API = '/api/v1/platform/';
/** Payslip endpoints (ESS and HR): always `Cache-Control: no-store` through the BFF (SAAS-P2C-12). */
export const PAYSLIP_API = /^\/api\/v1\/payroll\/payslips(?:[/?]|$)/;
/** Core's approval-link endpoints (`WorkflowLinkController`): no session needed. */
const PUBLIC_LINK_API = '/api/v1/core/workflow-links/';
/** Recruitment's candidate portal: the signed link / session in the body authenticates (no session, no token). */
const REC_PORTAL_API = '/api/v1/recruitment/portal/';
/** Recruitment's public career site: the career-site service account, never the visitor's own token. */
const REC_CAREER_SITE_API = '/api/v1/recruitment/career-site/';
/** A DEDICATED tenant's own realm (SP-8 decision c); the backend checks the issuer against the tenant too. */
const DEDICATED_REALM = /^yhrm-t-[a-z0-9-]{1,50}$/;

/** The issuer's realm name: `http://kc/realms/<name>` → `<name>`. */
function realmName(issuer: string): string {
  return issuer.slice(issuer.lastIndexOf('/realms/') + '/realms/'.length);
}

/** One login realm: its own cookie, session store and token endpoint. */
class SessionRealm {
  private readonly sessions = new Map<string, Session>();
  readonly cookie: string;
  private readonly keycloak: KeycloakClient;
  private readonly staticToken?: string;

  constructor(cookie: string, keycloak: KeycloakClient, staticToken?: string) {
    this.cookie = cookie;
    this.keycloak = keycloak;
    this.staticToken = staticToken;
  }

  find(req: IncomingMessage): { sid: string; session: Session } | undefined {
    const sid = parseCookies(req.headers.cookie)[this.cookie];
    if (!sid) return undefined;
    const session = this.sessions.get(sid);
    return session ? { sid, session } : undefined;
  }

  get client(): KeycloakClient {
    return this.keycloak;
  }

  /**
   * The Keycloak client of `realm`: a dedicated tenant realm (same server, same client id, public client) or, when
   * omitted, this session realm's own. Anything else is refused.
   */
  clientFor(realm?: string | null): KeycloakClient {
    if (!realm || realm === realmName(this.keycloak.issuer)) return this.keycloak;
    if (!DEDICATED_REALM.test(realm)) {
      throw Object.assign(new Error(`Not a tenant realm: ${realm}`), { status: 400, code: 'validation-failed' });
    }
    const issuer = `${this.keycloak.issuer.slice(0, this.keycloak.issuer.lastIndexOf('/realms/'))}/realms/${realm}`;
    return { issuer, clientId: this.keycloak.clientId };
  }

  get isStatic(): boolean {
    return !!this.staticToken;
  }

  /** A session from the tokens of an authorization-code login (step-up, Keycloak actions, leaver sign-in). */
  adopt(tokens: TokenResponse, client: KeycloakClient, previousSid?: string): { sid: string; session: Session } {
    if (previousSid) this.sessions.delete(previousSid);
    const claims = decodeJwt(tokens.access_token);
    const session: Session = {
      username: typeof claims.preferred_username === 'string' ? claims.preferred_username : 'user',
      client,
      accessToken: tokens.access_token,
      refreshToken: tokens.refresh_token,
      expiresAt: Date.now() + tokens.expires_in * 1000,
    };
    const sid = randomBytes(24).toString('base64url');
    this.sessions.set(sid, session);
    return { sid, session };
  }

  async login(username: string, password: string, realm?: string | null): Promise<{ sid: string; session: Session }> {
    let session: Session;
    const client = this.clientFor(realm);
    if (this.staticToken) {
      session = { username, client, accessToken: this.staticToken, expiresAt: Number.MAX_SAFE_INTEGER };
    } else {
      const tokens = await tokenRequest(client, { grant_type: 'password', username, password, scope: 'openid' });
      session = {
        username,
        client,
        accessToken: tokens.access_token,
        refreshToken: tokens.refresh_token,
        expiresAt: Date.now() + tokens.expires_in * 1000,
      };
    }
    const sid = randomBytes(24).toString('base64url');
    this.sessions.set(sid, session);
    return { sid, session };
  }

  logout(req: IncomingMessage) {
    const found = this.find(req);
    if (found) this.sessions.delete(found.sid);
  }

  drop(sid: string) {
    this.sessions.delete(sid);
  }

  async refreshIfNeeded(sid: string, session: Session): Promise<Session> {
    if (this.staticToken || Date.now() < session.expiresAt - 30_000 || !session.refreshToken) return session;
    const tokens = await tokenRequest(session.client, { grant_type: 'refresh_token', refresh_token: session.refreshToken });
    const next: Session = {
      username: session.username,
      client: session.client,
      accessToken: tokens.access_token,
      refreshToken: tokens.refresh_token ?? session.refreshToken,
      expiresAt: Date.now() + tokens.expires_in * 1000,
    };
    this.sessions.set(sid, next);
    return next;
  }

  setCookie(res: ServerResponse, sid: string) {
    res.setHeader('Set-Cookie', `${this.cookie}=${sid}; Path=/; HttpOnly; SameSite=Strict`);
  }

  clearCookie(res: ServerResponse) {
    res.setHeader('Set-Cookie', `${this.cookie}=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0`);
  }
}

type ProxiedRequest = IncomingMessage & { yhrmToken?: string };

export function devBff(options: DevBffOptions): Plugin {
  const tenant = new SessionRealm(TENANT_COOKIE, options.keycloak, options.staticToken);
  const operator = options.platform
    ? new SessionRealm(OPERATOR_COOKIE, options.platform.keycloak, options.platform.staticToken)
    : undefined;

  /** Resolves (and refreshes) the realm's session for a proxied call; answers 401 itself when there is none. */
  async function attachToken(realm: SessionRealm, req: ProxiedRequest, res: ServerResponse): Promise<boolean> {
    const found = realm.find(req);
    if (!found) {
      problem(res, 401, 'unauthenticated', 'No browser session; sign in first');
      return false;
    }
    try {
      req.yhrmToken = (await realm.refreshIfNeeded(found.sid, found.session)).accessToken;
      return true;
    } catch (err) {
      const e = err as Error & { code?: string };
      if (e.code === 'idp-unreachable') throw err;
      // Refresh token rejected (expired, revoked, or Keycloak was reset): drop the session so the SPA signs in again.
      realm.drop(found.sid);
      realm.clearCookie(res);
      problem(res, 401, 'unauthenticated', `Session expired (${e.message}); sign in again`);
      return false;
    }
  }

  async function login(
    realm: SessionRealm,
    req: IncomingMessage,
    res: ServerResponse,
    describe: (s: Session) => unknown,
  ) {
    const body = (await readJson(req)) as { username?: string; password?: string; realm?: string };
    if (!body.username || !body.password) {
      problem(res, 400, 'validation-failed', 'username and password are required');
      return;
    }
    // only the tenant session may sign in to a dedicated tenant realm
    if (body.realm && realm !== tenant) {
      problem(res, 400, 'validation-failed', 'realm is not accepted here');
      return;
    }
    const { sid, session } = await realm.login(body.username, body.password, body.realm);
    realm.setCookie(res, sid);
    json(res, 200, describe(session));
  }

  function logout(realm: SessionRealm, req: IncomingMessage, res: ServerResponse) {
    realm.logout(req);
    realm.clearCookie(res);
    res.statusCode = 204;
    res.end();
  }

  const tenantView = (s?: Session) => ({
    authenticated: !!s,
    username: s?.username ?? null,
    realm: s ? realmName(s.client.issuer) : null,
  });

  /**
   * Redirect-mode login through Keycloak (authorization code + PKCE), used when the SPA asks for more than the dev
   * login form can give (ADR-0005 §4): `acr_values` (step-up: Keycloak asks for the second factor and the new token
   * carries `acr`=step-up and a fresh `auth_time`), `kc_action` (UPDATE_PASSWORD, CONFIGURE_TOTP: Keycloak runs the
   * action and comes back) and `login_hint` (the former-employee sign-in by personal e-mail, US-SAAS-027, whose
   * one-time code is Keycloak's e-mail OTP authenticator, SP-8). Pending logins live 10 minutes, keyed by `state`.
   */
  const pending = new Map<
    string,
    { realm: SessionRealm; client: KeycloakClient; verifier: string; redirect: string; at: number }
  >();
  const PASS_THROUGH = ['acr_values', 'kc_action', 'login_hint', 'ui_locales'] as const;
  /** `organization=<alias>`: the Keycloak Organization to sign in to (linked accounts, BR-SAAS-044). */
  const ORGANIZATION = /^[a-z0-9-]{1,63}$/;

  function safeRedirect(value: string | null, fallback: string): string {
    return value && value.startsWith('/') && !value.startsWith('//') ? value : fallback;
  }

  function startAuthorization(realm: SessionRealm, req: IncomingMessage, res: ServerResponse, loginPage: string) {
    const url = new URL(req.url ?? '/', 'http://bff');
    const redirect = safeRedirect(url.searchParams.get('redirect'), '/');
    const asked: string[] = PASS_THROUGH.filter((p) => url.searchParams.get(p));
    const organization = url.searchParams.get('organization');
    const orgScope = organization && ORGANIZATION.test(organization) ? ` organization:${organization}` : '';
    if (orgScope) asked.push('organization');
    // `realm` (tenant session only) or the current session's realm: a step-up goes back to where the user signed in
    const askedRealm = realm === tenant ? url.searchParams.get('realm') : null;
    const client = askedRealm ? realm.clientFor(askedRealm) : (realm.find(req)?.session.client ?? realm.client);
    if (asked.length === 0 || realm.isStatic) {
      // Nothing Keycloak must do (or a static dev token, which cannot step up): the SPA's own login form.
      const reason = asked.length > 0 ? '&reason=step-up-unavailable' : '';
      const realmParam = askedRealm ? `&realm=${encodeURIComponent(askedRealm)}` : '';
      res.statusCode = 302;
      res.setHeader('Location', `${loginPage}?redirect=${encodeURIComponent(redirect)}${reason}${realmParam}`);
      res.end();
      return;
    }
    const now = Date.now();
    for (const [k, v] of pending) if (now - v.at > 600_000) pending.delete(k);
    const state = randomBytes(16).toString('base64url');
    const verifier = randomBytes(32).toString('base64url');
    pending.set(state, { realm, client, verifier, redirect, at: now });
    const auth = new URL(`${client.issuer}/protocol/openid-connect/auth`);
    auth.searchParams.set('response_type', 'code');
    auth.searchParams.set('client_id', client.clientId);
    auth.searchParams.set('redirect_uri', callbackUri(req));
    auth.searchParams.set('scope', `openid${orgScope}`);
    auth.searchParams.set('state', state);
    auth.searchParams.set('code_challenge', createHash('sha256').update(verifier).digest('base64url'));
    auth.searchParams.set('code_challenge_method', 'S256');
    for (const p of asked) if (p !== 'organization') auth.searchParams.set(p, url.searchParams.get(p) as string);
    // A step-up must authenticate again even inside a live Keycloak session (fresh auth_time).
    if (url.searchParams.get('acr_values')) auth.searchParams.set('max_age', '0');
    res.statusCode = 302;
    res.setHeader('Location', auth.toString());
    res.end();
  }

  async function finishAuthorization(req: IncomingMessage, res: ServerResponse) {
    const url = new URL(req.url ?? '/', 'http://bff');
    const state = url.searchParams.get('state') ?? '';
    const found = pending.get(state);
    pending.delete(state);
    const back = (location: string) => {
      res.statusCode = 302;
      res.setHeader('Location', location);
      res.end();
    };
    if (!found) {
      back('/login?reason=login-expired');
      return;
    }
    const loginPage = found.realm === operator ? '/platform/login' : '/login';
    const error = url.searchParams.get('error');
    if (error || !url.searchParams.get('code')) {
      // e.g. the user cancelled the Keycloak action: back where they were, the old session is untouched
      back(error === 'access_denied' ? found.redirect : `${loginPage}?reason=idp-error`);
      return;
    }
    const tokens = await tokenRequest(found.client, {
      grant_type: 'authorization_code',
      code: url.searchParams.get('code') as string,
      redirect_uri: callbackUri(req),
      code_verifier: found.verifier,
    });
    const { sid } = found.realm.adopt(tokens, found.client, found.realm.find(req)?.sid);
    found.realm.setCookie(res, sid);
    back(found.redirect);
  }

  return {
    name: 'yhrm-dev-bff',
    config: () => ({
      server: {
        proxy: {
          '/api': {
            target: options.apiTarget,
            changeOrigin: true,
            // SSE (/notifications/stream) must not be buffered
            configure(proxy) {
              proxy.on('proxyReq', (proxyReq, req) => {
                const token = (req as ProxiedRequest).yhrmToken;
                // Only the session's token reaches the backend, never one the browser sent itself.
                proxyReq.removeHeader('Authorization');
                if (token) proxyReq.setHeader('Authorization', `Bearer ${token}`);
              });
              // BR-SAAS-077 / SAAS-P2C-12: the BFF never lets a payslip answer be cached, whatever the backend sent
              proxy.on('proxyRes', (proxyRes, req) => {
                if (PAYSLIP_API.test(req.url ?? '')) {
                  proxyRes.headers['cache-control'] = 'no-store';
                  proxyRes.headers.pragma = 'no-cache';
                }
              });
            },
          },
        },
      },
    }),
    configureServer(server) {
      server.middlewares.use(async (req, res, next) => {
        const path = (req.url ?? '').split('?')[0];
        try {
          // ------------------------------------------------------------ operator back-office (separate session)
          if (path.startsWith(PLATFORM_API)) {
            if (!operator) {
              problem(res, 401, 'platform-disabled', 'The dev BFF has no operator realm configured');
              return;
            }
            // The operator token or nothing: a tenant session never opens /api/v1/platform/**.
            if (await attachToken(operator, req as ProxiedRequest, res)) next();
            return;
          }
          if (path.startsWith('/bff/platform/')) {
            if (!operator) {
              problem(res, 404, 'platform-disabled', 'The dev BFF has no operator realm configured');
              return;
            }
            if (path === '/bff/platform/session' && req.method === 'GET') {
              json(res, 200, operatorView(operator.find(req)?.session));
              return;
            }
            if (path === '/bff/platform/login' && req.method === 'POST') {
              await login(operator, req, res, operatorView);
              return;
            }
            if (path === '/bff/platform/login' && req.method === 'GET') {
              startAuthorization(operator, req, res, '/platform/login');
              return;
            }
            if (path === '/bff/platform/logout' && req.method === 'POST') {
              logout(operator, req, res);
              return;
            }
            next();
            return;
          }
          // ------------------------------------------------------------ no session (BR-CORE-059)
          // The e-mail approval link authenticates with the signed one-time token in the body: proxied as is,
          // without a session or a token (the page is opened from a mail client, usually not signed in).
          if (path.startsWith(PUBLIC_LINK_API) || path.startsWith(REC_PORTAL_API)) {
            next();
            return;
          }
          if (path.startsWith(REC_CAREER_SITE_API) && options.careerSiteToken) {
            (req as ProxiedRequest).yhrmToken = options.careerSiteToken;
            next();
            return;
          }
          // ------------------------------------------------------------ tenant session
          if (path.startsWith('/api/')) {
            if (await attachToken(tenant, req as ProxiedRequest, res)) next();
            return;
          }
          if (path === '/bff/session' && req.method === 'GET') {
            json(res, 200, tenantView(tenant.find(req)?.session));
            return;
          }
          if (path === '/bff/login' && req.method === 'POST') {
            await login(tenant, req, res, tenantView);
            return;
          }
          if (path === '/bff/login' && req.method === 'GET') {
            // Redirect-mode login of the real BFF: Keycloak when the SPA asks for step-up / an action / a login
            // hint, otherwise the SPA login form.
            startAuthorization(tenant, req, res, '/login');
            return;
          }
          if (path === '/bff/callback' && req.method === 'GET') {
            await finishAuthorization(req, res);
            return;
          }
          if (path === '/bff/logout' && req.method === 'POST') {
            logout(tenant, req, res);
            return;
          }
          next();
        } catch (err) {
          const e = err as Error & { status?: number; code?: string };
          problem(res, e.status ?? 502, e.code ?? 'bff-error', e.message);
        }
      });
    },
  };
}

/**
 * What the console shows of the operator: name and realm roles read from the access token (the BFF holds it, so the
 * SPA still never sees a token). The backend stays authoritative: it reads the same claims on every call.
 */
function operatorView(s?: Session) {
  if (!s) return { authenticated: false, username: null, name: null, operatorId: null, roles: [] };
  const claims = decodeJwt(s.accessToken);
  const realmAccess = claims.realm_access as { roles?: unknown } | undefined;
  const roles = Array.isArray(realmAccess?.roles) ? realmAccess.roles.map(String) : [];
  const name = typeof claims.name === 'string' && claims.name.trim() ? claims.name : null;
  return {
    authenticated: true,
    username: typeof claims.preferred_username === 'string' ? claims.preferred_username : s.username,
    name,
    operatorId: typeof claims.sub === 'string' ? claims.sub : null,
    roles,
  };
}

/** Payload of a JWT without verification (dev only: the token came from our own token request or the env). */
function decodeJwt(token: string): Record<string, unknown> {
  const part = token.split('.')[1];
  if (!part) return {};
  try {
    return JSON.parse(Buffer.from(part, 'base64url').toString('utf8')) as Record<string, unknown>;
  } catch {
    return {};
  }
}

interface TokenResponse {
  access_token: string;
  refresh_token?: string;
  expires_in: number;
}

async function tokenRequest(kc: KeycloakClient, params: Record<string, string>): Promise<TokenResponse> {
  const form = new URLSearchParams({ client_id: kc.clientId, ...params });
  if (kc.clientSecret) form.set('client_secret', kc.clientSecret);
  const response = await fetch(`${kc.issuer}/protocol/openid-connect/token`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: form,
  }).catch((e: Error) => {
    throw Object.assign(new Error(`Keycloak unreachable at ${kc.issuer}: ${e.message}`), {
      status: 502,
      code: 'idp-unreachable',
    });
  });
  if (!response.ok) {
    const text = await response.text();
    let detail = text;
    try {
      const parsed = JSON.parse(text) as { error_description?: string; error?: string };
      detail = parsed.error_description ?? parsed.error ?? text;
    } catch {
      /* plain text */
    }
    throw Object.assign(new Error(detail), {
      status: response.status === 401 ? 401 : 502,
      code: response.status === 401 ? 'invalid-credentials' : 'idp-error',
    });
  }
  return (await response.json()) as TokenResponse;
}

/** Where Keycloak sends the browser back: this dev server, as the browser reached it. */
function callbackUri(req: IncomingMessage): string {
  return `http://${req.headers.host ?? 'localhost:5173'}/bff/callback`;
}

function parseCookies(header: string | undefined): Record<string, string> {
  const out: Record<string, string> = {};
  for (const part of (header ?? '').split(';')) {
    const [k, ...v] = part.trim().split('=');
    if (k) out[k] = decodeURIComponent(v.join('='));
  }
  return out;
}

function readJson(req: IncomingMessage): Promise<unknown> {
  return new Promise((resolve, reject) => {
    let data = '';
    req.on('data', (chunk: Buffer) => {
      data += chunk.toString('utf8');
    });
    req.on('end', () => {
      try {
        resolve(data ? JSON.parse(data) : {});
      } catch (e) {
        reject(e);
      }
    });
    req.on('error', reject);
  });
}

function json(res: ServerResponse, status: number, body: unknown) {
  res.statusCode = status;
  res.setHeader('Content-Type', 'application/json; charset=utf-8');
  res.end(JSON.stringify(body));
}

function problem(res: ServerResponse, status: number, code: string, detail: string) {
  res.statusCode = status;
  res.setHeader('Content-Type', 'application/problem+json; charset=utf-8');
  res.end(JSON.stringify({ type: `urn:yourhrm:problem:${code}`, title: code, status, detail, code }));
}

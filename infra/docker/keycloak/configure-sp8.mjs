#!/usr/bin/env node
/**
 * SP-8 (ADR-0005, R2-04): configures the tenant realm `yourhrm` of a running Keycloak through the admin REST API.
 * Idempotent; dev-reset runs it after every `up`, and it upgrades an existing keycloak-data volume. Needs the extension
 * jar mounted (infra/keycloak-extensions, provider `yhrm-email-otp`).
 *
 *   node infra/docker/keycloak/configure-sp8.mjs [--url http://localhost:8180] [--realm yourhrm]
 *
 * What it sets:
 *   - Organizations on, SMTP -> Mailpit (dev), login / e-mail theme `yourhrm`, vi + en;
 *   - acr.loa.map {"basic":1,"step-up":2}: the BFF's acr_values=step-up asks for level 2;
 *   - user profile: unmanaged attributes ADMIN_EDIT, so the backend's yhrm_login_mode / yhrm_mfa_required are kept;
 *   - the backend's service-account client yhrm-backend-admin (from realm-yourhrm.json) when the realm predates it;
 *   - in realm `master`: the realm-administration client yhrm-realm-admin (client credentials, role create-realm;
 *     dev secret yhrm_realm_admin_dev). SP-8 decision c: the backend creates the own realm yhrm-t-<slug> of every
 *     DEDICATED tenant with it (copied from this realm) and, as the creator, administers it;
 *   - client scope `organization` (D-dev3-14): its built-in Organization Membership mapper emits the claim
 *     `organization` as JSON {alias: {id, yhrm_tenant_id: [...]}} (attributes + id on), optional on yourhrm-web. The
 *     BFF asks for scope `organization:<slug>` so a person in several Organizations gets exactly the chosen one;
 *     the backend's TenantContextFilter takes the tenant from it (0 or 2+ Organizations -> 403, never a guess). A
 *     DEDICATED realm copies the scope from this realm's partial export;
 *   - D-dev3-15 (BR-SAAS-040/041): claim `identity_provider` (user session note, the broker of an SSO sign-in) on
 *     yourhrm-web; client yhrm-keycloak-callback (client credentials, no roles, dev secret yhrm_kc_callback_dev) that
 *     the first-broker-login step uses to call the backend; first-broker-login flow "yhrm sso link existing" =
 *     only `yhrm-sso-jit-link` (asks the backend for the ONE existing user, never creates one; fail-closed). The
 *     backend sets it on every broker it creates (yhrm.saas.identity.sso.first-broker-login-flow);
 *   - browser flow "yhrm browser" (bound as the realm's browser flow):
 *
 *       Cookie                                                      ALTERNATIVE
 *       Identity Provider Redirector (kc_idp_hint)                  ALTERNATIVE
 *       yhrm organization                                           ALTERNATIVE
 *         yhrm conditional organization                             CONDITIONAL
 *           Condition - user configured                             REQUIRED
 *           Organization Identity-First Login                       ALTERNATIVE (home IdP by e-mail domain)
 *       yhrm forms                                                  ALTERNATIVE
 *         Username form                                             REQUIRED   (login_hint pre-fills it)
 *         yhrm former employee                                      CONDITIONAL
 *           Condition - user attribute yhrm_login_mode=EMAIL_OTP    REQUIRED
 *           YourHRM e-mail one-time code                            REQUIRED   (US-SAAS-027: the only factor)
 *         yhrm employee                                             CONDITIONAL
 *           Condition - user attribute yhrm_login_mode=EMAIL_OTP    REQUIRED   (negated: everyone else)
 *           yhrm level 1                                            CONDITIONAL
 *             Condition - level of authentication 1                 REQUIRED
 *             YourHRM SSO-only guard                                REQUIRED   (yhrm_sso_only=true: "use SSO")
 *             Password form                                         REQUIRED
 *             yhrm MFA by role                                      CONDITIONAL
 *               Condition - user attribute yhrm_mfa_required=true   REQUIRED
 *               yhrm second factor                                  REQUIRED
 *                 OTP form (TOTP)                                   ALTERNATIVE
 *                 YourHRM e-mail one-time code                      ALTERNATIVE
 *           yhrm level 2 (step-up)                                  CONDITIONAL
 *             Condition - level of authentication 2 (max age 300)   REQUIRED
 *             yhrm step-up factor                                   REQUIRED
 *               OTP form (TOTP)                                     ALTERNATIVE
 *               YourHRM e-mail one-time code                        ALTERNATIVE
 */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';

const FLOW = 'yhrm browser';
const LINK_FLOW = 'yhrm sso link existing';
const OTP_CONFIG = { length: '6', ttlSeconds: '300', maxAttempts: '5', resendSeconds: '60' };

const { values: args } = parseArgs({
  options: {
    url: { type: 'string', default: process.env.YHRM_KEYCLOAK_URL ?? 'http://localhost:8180' },
    realm: { type: 'string', default: 'yourhrm' },
    admin: { type: 'string', default: process.env.KEYCLOAK_ADMIN ?? 'admin' },
    password: { type: 'string', default: process.env.KEYCLOAK_ADMIN_PASSWORD ?? 'admin_dev' },
    'realm-admin-secret': { type: 'string', default: process.env.YHRM_KEYCLOAK_REALM_ADMIN_CLIENT_SECRET ?? 'yhrm_realm_admin_dev' },
  },
});
const base = `${args.url.replace(/\/$/, '')}/admin/realms/${args.realm}`;
const q = encodeURIComponent;

async function adminToken() {
  const res = await fetch(`${args.url}/realms/master/protocol/openid-connect/token`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ client_id: 'admin-cli', username: args.admin, password: args.password, grant_type: 'password' }),
  });
  if (!res.ok) throw new Error(`Keycloak admin login failed: ${res.status} ${await res.text()}`);
  return (await res.json()).access_token;
}

const token = await adminToken();

async function req(method, path, body, root = base) {
  const res = await fetch(root + path, {
    method,
    headers: { Authorization: `Bearer ${token}`, ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}) },
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  if (!res.ok) throw new Error(`${method} ${path} -> ${res.status} ${await res.text()}`);
  const text = await res.text();
  return text && (res.headers.get('content-type') ?? '').startsWith('application/json') ? JSON.parse(text) : null;
}

async function realmSettings() {
  const rep = await req('GET', '');
  rep.organizationsEnabled = true; // one Organization per tenant (ADR-0005, BR-SAAS-003)
  rep.smtpServer = {
    host: 'mailpit', port: '1025', from: 'no-reply@yourhrm.local', fromDisplayName: 'YourHRM',
    auth: 'false', ssl: 'false', starttls: 'false',
  };
  rep.loginTheme = 'yourhrm';
  rep.emailTheme = 'yourhrm';
  rep.internationalizationEnabled = true;
  rep.supportedLocales = ['vi', 'en'];
  rep.defaultLocale = rep.defaultLocale || 'vi';
  rep.attributes = { ...(rep.attributes ?? {}), 'acr.loa.map': JSON.stringify({ basic: 1, 'step-up': 2 }) };
  await req('PUT', '', rep);
  const profile = await req('GET', '/users/profile');
  profile.unmanagedAttributePolicy = 'ADMIN_EDIT';
  await req('PUT', '/users/profile', profile);
}

/**
 * The SaaS identity adapter's client (client credentials, realm-management roles), as realm-yourhrm.json has it; the
 * roles are synced on an existing client too (view-clients came with SP-8 decision c: the partial export that seeds
 * a dedicated tenant realm).
 */
async function backendAdminClient() {
  const here = dirname(fileURLToPath(import.meta.url));
  const realm = JSON.parse(readFileSync(join(here, 'realm-yourhrm.json'), 'utf8'));
  if ((await req('GET', '/clients?clientId=yhrm-backend-admin')).length === 0) {
    await req('POST', '/clients', realm.clients.find((c) => c.clientId === 'yhrm-backend-admin'));
  }
  const [client] = await req('GET', '/clients?clientId=yhrm-backend-admin');
  const sa = await req('GET', `/clients/${client.id}/service-account-user`);
  const [rm] = await req('GET', '/clients?clientId=realm-management');
  const wanted = realm.users.find((u) => u.username === 'service-account-yhrm-backend-admin').clientRoles['realm-management'];
  const roles = (await req('GET', `/clients/${rm.id}/roles`)).filter((r) => wanted.includes(r.name));
  await req('POST', `/users/${sa.id}/role-mappings/clients/${rm.id}`, roles);
}

/**
 * SP-8 decision c: master-realm client that creates the DEDICATED tenants' realms (role create-realm). Keycloak makes
 * the creator of a realm its administrator, so no master `admin` role is needed.
 */
async function realmAdminClient() {
  const master = `${args.url.replace(/\/$/, '')}/admin/realms/master`;
  const clientId = 'yhrm-realm-admin';
  if ((await req('GET', `/clients?clientId=${clientId}`, undefined, master)).length === 0) {
    await req('POST', '/clients', {
      clientId, name: 'YourHRM backend: dedicated tenant realms', enabled: true, protocol: 'openid-connect',
      publicClient: false, clientAuthenticatorType: 'client-secret', secret: args['realm-admin-secret'],
      serviceAccountsEnabled: true, standardFlowEnabled: false, directAccessGrantsEnabled: false,
      implicitFlowEnabled: false,
    }, master);
  }
  const [client] = await req('GET', `/clients?clientId=${clientId}`, undefined, master);
  const sa = await req('GET', `/clients/${client.id}/service-account-user`, undefined, master);
  const role = await req('GET', '/roles/create-realm', undefined, master);
  await req('POST', `/users/${sa.id}/role-mappings/realm`, [role], master);
}

/**
 * D-dev3-14: the Organization Membership mapper of the `organization` scope with the Organization's attributes (the
 * tenant id, ATTR yhrm_tenant_id) and id, as JSON; the scope optional on the web client (requested per login).
 */
async function organizationScope() {
  let [scope] = (await req('GET', '/client-scopes')).filter((s) => s.name === 'organization');
  if (!scope) {
    await req('POST', '/client-scopes', {
      name: 'organization', protocol: 'openid-connect',
      description: 'Additional claims about the organization a subject belongs to',
      attributes: { 'include.in.token.scope': 'true', 'display.on.consent.screen': 'false' },
    });
    [scope] = (await req('GET', '/client-scopes')).filter((s) => s.name === 'organization');
  }
  const config = {
    'claim.name': 'organization', 'jsonType.label': 'JSON', multivalued: 'true',
    addOrganizationAttributes: 'true', addOrganizationId: 'true',
    'id.token.claim': 'true', 'access.token.claim': 'true', 'introspection.token.claim': 'true',
  };
  const mappers = await req('GET', `/client-scopes/${scope.id}/protocol-mappers/models`);
  const mapper = mappers.find((m) => m.protocolMapper === 'oidc-organization-membership-mapper');
  if (mapper) {
    await req('PUT', `/client-scopes/${scope.id}/protocol-mappers/models/${mapper.id}`, { ...mapper, config });
  } else {
    await req('POST', `/client-scopes/${scope.id}/protocol-mappers/models`, {
      name: 'organization', protocol: 'openid-connect', protocolMapper: 'oidc-organization-membership-mapper', config,
    });
  }
  const [web] = await req('GET', '/clients?clientId=yourhrm-web');
  if (web && !(await req('GET', `/clients/${web.id}/optional-client-scopes`)).some((s) => s.name === 'organization')) {
    await req('PUT', `/clients/${web.id}/optional-client-scopes/${scope.id}`);
  }
}

/** D-dev3-15 (3): the client the first-broker-login step authenticates to the backend with (realm-yourhrm.json). */
async function callbackClient() {
  const here = dirname(fileURLToPath(import.meta.url));
  const realm = JSON.parse(readFileSync(join(here, 'realm-yourhrm.json'), 'utf8'));
  if ((await req('GET', '/clients?clientId=yhrm-keycloak-callback')).length === 0) {
    await req('POST', '/clients', realm.clients.find((c) => c.clientId === 'yhrm-keycloak-callback'));
  }
}

/** D-dev3-15 (2): the broker of an SSO sign-in (user session note identity_provider) as a token claim. */
async function identityProviderClaim() {
  const [web] = await req('GET', '/clients?clientId=yourhrm-web');
  if (!web) return;
  const name = 'identity_provider (session note)';
  const mappers = await req('GET', `/clients/${web.id}/protocol-mappers/models`);
  if (mappers.some((m) => m.name === name)) return;
  await req('POST', `/clients/${web.id}/protocol-mappers/models`, {
    name, protocol: 'openid-connect', protocolMapper: 'oidc-usersessionmodel-note-mapper',
    config: {
      'user.session.note': 'identity_provider', 'claim.name': 'identity_provider', 'jsonType.label': 'String',
      'id.token.claim': 'true', 'access.token.claim': 'true', 'introspection.token.claim': 'true',
    },
  });
}

/**
 * D-dev3-15 (3): first-broker-login flow "yhrm sso link existing" with the one step yhrm-sso-jit-link. Brokers point
 * at it, so it is completed in place, never deleted.
 */
async function linkFlow() {
  if (!(await req('GET', '/authentication/flows')).some((f) => f.alias === LINK_FLOW)) {
    await req('POST', '/authentication/flows', {
      alias: LINK_FLOW, providerId: 'basic-flow', topLevel: true, builtIn: false,
      description: 'YourHRM first SSO sign-in: link to the one existing user the backend names; never create (D-dev3-15)',
    });
  }
  if (!(await executions(LINK_FLOW)).some((e) => e.providerId === 'yhrm-sso-jit-link')) {
    await addExecution(LINK_FLOW, 'yhrm-sso-jit-link', 'REQUIRED');
  }
}

const executions = (flow) => req('GET', `/authentication/flows/${q(flow)}/executions`);

async function setRequirement(parent, match, requirement) {
  const all = (await executions(parent)).filter((e) => e.level === 0 && match(e));
  const ex = all[all.length - 1];
  ex.requirement = requirement;
  await req('PUT', `/authentication/flows/${q(parent)}/executions`, ex);
  return ex;
}

async function addExecution(parent, provider, requirement, config) {
  await req('POST', `/authentication/flows/${q(parent)}/executions/execution`, { provider });
  const ex = await setRequirement(parent, (e) => e.providerId === provider, requirement);
  if (config) await req('POST', `/authentication/executions/${ex.id}/config`, { alias: config[0], config: config[1] });
}

async function addFlow(parent, alias, requirement, description = '') {
  await req('POST', `/authentication/flows/${q(parent)}/executions/flow`, {
    alias, type: 'basic-flow', provider: 'registration-page-form', description,
  });
  await setRequirement(parent, (e) => e.displayName === alias, requirement);
}

async function otpChoice(parent) {
  await addExecution(parent, 'auth-otp-form', 'ALTERNATIVE');
  await addExecution(parent, 'yhrm-email-otp', 'ALTERNATIVE', [`${parent} e-mail code`, OTP_CONFIG]);
}

const attribute = (alias, name, value, not) => [alias, { attribute_name: name, attribute_expected_value: value, not: String(not) }];

async function buildFlow() {
  const rep = await req('GET', '');
  if (rep.browserFlow === FLOW) {
    // unbind, then rebuild from scratch
    await req('PUT', '', { ...rep, browserFlow: 'browser' });
  }
  for (const f of await req('GET', '/authentication/flows')) {
    if (f.alias === FLOW) await req('DELETE', `/authentication/flows/${f.id}`);
  }
  await req('POST', '/authentication/flows', {
    alias: FLOW, providerId: 'basic-flow', topLevel: true, builtIn: false,
    description: 'YourHRM browser login: step-up, MFA by role, leaver OTP (SP-8)',
  });
  await addExecution(FLOW, 'auth-cookie', 'ALTERNATIVE');
  // D-dev3-15: kc_idp_hint (SSO test sign-in, the BFF) and Organization home-IdP discovery by e-mail domain, as in
  // Keycloak's own browser flow
  await addExecution(FLOW, 'identity-provider-redirector', 'ALTERNATIVE');
  await addFlow(FLOW, 'yhrm organization', 'ALTERNATIVE', 'Keycloak Organizations: identity-first, home IdP by domain');
  await addFlow('yhrm organization', 'yhrm conditional organization', 'CONDITIONAL');
  await addExecution('yhrm conditional organization', 'conditional-user-configured', 'REQUIRED');
  await addExecution('yhrm conditional organization', 'organization', 'ALTERNATIVE');
  await addFlow(FLOW, 'yhrm forms', 'ALTERNATIVE');
  await addExecution('yhrm forms', 'auth-username-form', 'REQUIRED');

  await addFlow('yhrm forms', 'yhrm former employee', 'CONDITIONAL', 'US-SAAS-027: e-mail one-time code only');
  await addExecution('yhrm former employee', 'conditional-user-attribute', 'REQUIRED',
    attribute('yhrm is former employee', 'yhrm_login_mode', 'EMAIL_OTP', false));
  await addExecution('yhrm former employee', 'yhrm-email-otp', 'REQUIRED', ['yhrm leaver e-mail code', OTP_CONFIG]);

  await addFlow('yhrm forms', 'yhrm employee', 'CONDITIONAL', 'Password, MFA by role, step-up');
  await addExecution('yhrm employee', 'conditional-user-attribute', 'REQUIRED',
    attribute('yhrm is not former employee', 'yhrm_login_mode', 'EMAIL_OTP', true));
  await addFlow('yhrm employee', 'yhrm level 1', 'CONDITIONAL');
  await addExecution('yhrm level 1', 'conditional-level-of-authentication', 'REQUIRED',
    ['yhrm loa 1', { 'loa-condition-level': '1', 'loa-max-age': '36000' }]);
  await addExecution('yhrm level 1', 'yhrm-sso-only-guard', 'REQUIRED');      // D-dev3-15 (1), before the password
  await addExecution('yhrm level 1', 'auth-password-form', 'REQUIRED');
  await addFlow('yhrm level 1', 'yhrm MFA by role', 'CONDITIONAL', 'US-SAAS-024: yhrm_mfa_required set by SaaS');
  await addExecution('yhrm MFA by role', 'conditional-user-attribute', 'REQUIRED',
    attribute('yhrm mfa required', 'yhrm_mfa_required', 'true', false));
  await addFlow('yhrm MFA by role', 'yhrm second factor', 'REQUIRED');
  await otpChoice('yhrm second factor');

  await addFlow('yhrm employee', 'yhrm level 2', 'CONDITIONAL', 'ADR-0005 §4: step-up (acr_values=step-up)');
  await addExecution('yhrm level 2', 'conditional-level-of-authentication', 'REQUIRED',
    ['yhrm loa 2', { 'loa-condition-level': '2', 'loa-max-age': '300' }]);
  await addFlow('yhrm level 2', 'yhrm step-up factor', 'REQUIRED');
  await otpChoice('yhrm step-up factor');

  await req('PUT', '', { ...(await req('GET', '')), browserFlow: FLOW });
}

await realmSettings();
await backendAdminClient();
await realmAdminClient();
await organizationScope();
await callbackClient();
await identityProviderClaim();
await buildFlow();
await linkFlow();
for (const f of [FLOW, LINK_FLOW]) {
  console.log(f);
  for (const e of await executions(f)) console.log(`  ${'  '.repeat(e.level)}${e.displayName}  [${e.requirement}]`);
}
console.log(`Realm ${args.realm}: SP-8 configuration applied.`);

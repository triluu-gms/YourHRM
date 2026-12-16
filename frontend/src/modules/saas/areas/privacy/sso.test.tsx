import { beforeEach, describe, expect, it, vi } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { reauthenticate } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import type { SsoConnectionView, SsoPolicyView } from './api';
import { SsoPage } from './SsoPage';
import { meSaas } from './testing';

vi.mock('@/shared/auth', async (importOriginal) => ({
  ...(await importOriginal<Record<string, unknown>>()),
  reauthenticate: vi.fn(),
}));

const SSO = `${API}/saas/identity/sso`;
const C1 = '018f0000-0000-7000-8000-00000000c001';

const google: SsoConnectionView = {
  id: C1,
  brokerAlias: 't0000000000a1-google',
  connection: {
    alias: 'google',
    preset: 'GOOGLE',
    displayName: 'Google ACME',
    clientId: 'cid',
    matchClaim: 'EMAIL',
    emailDomains: ['acme.vn'],
    jitLink: true,
    enabled: true,
  },
  clientSecretSet: true,
  syncStatus: 'FAILED',
  syncError: 'keycloak down',
  syncedAt: null,
  version: 3,
  redirectUri: 'https://id.example.test/realms/yourhrm/broker/t0000000000a1-google/endpoint',
  testLoginAt: null,
  testLoginUrl: '/bff/login?redirect=%2Fsaas%2Fsecurity%2Fsso%3Ftested%3Dc001&kc_idp_hint=t0000000000a1-google',
};
const policy: SsoPolicyView = {
  ssoOnlyRoleCodes: [],
  ownerPasswordKept: true,
  version: 0,
  enabledConnections: 1,
  testedConnections: 0,
  localAdmins: 1,
};

beforeEach(async () => {
  await changeLanguage('en');
  server.use(
    http.get(`${API}/core/me`, () => HttpResponse.json(meSaas())),
    http.get(`${API}/core/roles`, () => HttpResponse.json([{ id: 'r2', code: 'HR_STAFF', nameVi: 'Nhân sự', nameEn: 'HR staff' }])),
    http.get(`${SSO}/connections`, () => HttpResponse.json([google])),
    http.get(`${SSO}/policy`, () => HttpResponse.json(policy)),
  );
});

describe('SsoPage', () => {
  it('lists connections with their sync state and creates an Entra connection, showing field violations', async () => {
    const bodies: Record<string, unknown>[] = [];
    server.use(
      http.post(`${SSO}/connections`, async ({ request }) => {
        const body = (await request.json()) as Record<string, unknown>;
        bodies.push(body);
        if (bodies.length === 1) return problem(422, 'invalid-sso-connection', 'not valid', { violations: { entraTenant: 'bad directory id' } });
        return HttpResponse.json({ ...google, id: 'x', connection: { ...google.connection, ...body } }, { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<SsoPage />);
    expect(await screen.findByText('Google ACME')).toBeInTheDocument();
    expect(screen.getByText('Sync failed')).toBeInTheDocument();
    expect(screen.getByText('acme.vn')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Add connection' }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText('Provider'));
    await user.click(await screen.findByText('Microsoft Entra ID (Microsoft 365)'));
    await user.type(within(drawer).getByLabelText('Alias'), 'entra');
    await user.type(within(drawer).getByLabelText('Button label'), 'Microsoft 365');
    await user.type(within(drawer).getByLabelText('Directory (tenant) ID'), 'nope');
    await user.type(within(drawer).getByLabelText('Client ID'), 'app-1');
    await user.type(within(drawer).getByLabelText('Client secret'), 's3cret');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    expect(await within(drawer).findByText('bad directory id')).toBeInTheDocument();
    expect(bodies[0]).toMatchObject({ alias: 'entra', preset: 'ENTRA', clientId: 'app-1', clientSecret: 's3cret', matchClaim: 'EMAIL', jitLink: true, enabled: false });
    expect(bodies[0]).not.toHaveProperty('samlSsoUrl');

    const tenantId = within(drawer).getByLabelText('Directory (tenant) ID');
    await user.clear(tenantId);
    await user.type(tenantId, 'acme.onmicrosoft.com');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(bodies).toHaveLength(2));
    expect(bodies[1]).toMatchObject({ entraTenant: 'acme.onmicrosoft.com' });
  });

  it('edits with the version read, keeping the secret when left empty', async () => {
    let put: { url: string; body: Record<string, unknown> } | undefined;
    server.use(
      http.put(`${SSO}/connections/${C1}`, async ({ request }) => {
        put = { url: request.url, body: (await request.json()) as Record<string, unknown> };
        return HttpResponse.json(google);
      }),
    );
    const user = userEvent.setup();
    renderPage(<SsoPage />);
    await user.click(await screen.findByRole('button', { name: 'Edit' }));
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByText('Leave empty to keep the stored secret.')).toBeInTheDocument();
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(put?.url).toContain('version=3'));
    expect(put?.body).toMatchObject({ alias: 'google', clientSecret: null, emailDomains: ['acme.vn'] });
  });

  it('saves the SSO-only roles and asks for step-up when the server requires it', async () => {
    server.use(http.put(`${SSO}/policy`, () => problem(403, 'step-up-required', 'MFA needed')));
    const user = userEvent.setup();
    renderPage(<SsoPage />, { path: '/saas/security/sso' });
    expect(await screen.findByText('Google ACME')).toBeInTheDocument();
    await user.click(screen.getByLabelText('Roles that must use SSO'));
    await user.click(await screen.findByText('HR staff'));
    await user.click(screen.getByRole('button', { name: 'Save SSO policy' }));
    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('button', { name: 'Sign in again' }));
    await waitFor(() => expect(reauthenticate).toHaveBeenCalledWith('/saas/security/sso', { acr: 'step-up' }));
  });

  it('offers a test sign-in, records it on return and warns without a local admin (D-dev3-09)', async () => {
    let tested: string | undefined;
    const synced = { ...google, syncStatus: 'SYNCED', syncError: null };
    server.use(
      http.get(`${SSO}/connections`, () => HttpResponse.json([tested ? { ...synced, testLoginAt: '2026-12-16T02:00:00Z' } : synced])),
      http.get(`${SSO}/policy`, () =>
        HttpResponse.json({ ...policy, ssoOnlyRoleCodes: ['HR_STAFF'], localAdmins: 0, testedConnections: tested ? 1 : 0 }),
      ),
      http.post(`${SSO}/connections/:id/test-login`, ({ params }) => {
        tested = params.id as string;
        return HttpResponse.json({ ...synced, testLoginAt: '2026-12-16T02:00:00Z' });
      }),
    );
    window.history.replaceState(null, '', '/saas/security/sso?tested=' + C1);
    renderPage(<SsoPage />, { path: '/saas/security/sso' });
    await waitFor(() => expect(tested).toBe(C1));
    expect(window.location.search).toBe('');
    expect(await screen.findByText('Test sign-in recorded')).toBeInTheDocument();
    expect(await screen.findByText(/Test sign-in OK/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Test sign-in' })).toHaveAttribute('href', synced.testLoginUrl);
    expect(screen.getByText(/nobody can get in to fix SSO/)).toBeInTheDocument();
    expect(screen.getByText('Local admins with MFA (emergency sign-in): 0')).toBeInTheDocument();
  });

  it('is read-only without the update permission', async () => {
    server.use(http.get(`${API}/core/me`, () => HttpResponse.json(meSaas(P.IDENTITY_POLICY_VIEW))));
    renderPage(<SsoPage />);
    expect(await screen.findByText('Google ACME')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Add connection' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Edit' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save SSO policy' })).not.toBeInTheDocument();
  });
});

import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { Me } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { meSaas } from '../golive/testSupport';
import type { ApiClientView, ApiScope } from './api';
import { ApiClientsPage, scopeLabel } from './ApiClientsPage';

const asMe = (me: Me) => http.get(`${API}/core/me`, () => HttpResponse.json(me));
const ID = '018f0000-0000-7000-8000-00000000c001';

const scopes: ApiScope[] = [
  { code: 'employees:read', labelVi: 'Đọc nhân viên', labelEn: 'Read employees' },
  { code: 'personal_data:read', labelVi: 'Xem dữ liệu cá nhân', labelEn: 'See personal data' },
];

const view = (extra: Partial<ApiClientView['client']> = {}): ApiClientView => ({
  client: {
    tenantId: 't',
    id: ID,
    name: 'HRIS sync',
    kind: 'API_KEY',
    clientId: 'yhk_0123456789abcdef01234567',
    secretLast4: 'Wxyz',
    scopes: ['employees:read'],
    legalEntityIds: [],
    status: 'ACTIVE',
    createdAt: '2026-12-15T01:00:00Z',
    ...extra,
  },
  expired: false,
  requestsToday: 12,
  requests30d: 340,
  errors30d: 1,
  throttled30d: 0,
  lastUsedAt: '2026-12-15T02:00:00Z',
});

beforeEach(async () => {
  server.use(
    asMe(meSaas(P.API_CLIENT_VIEW, P.API_CLIENT_UPDATE)),
    http.get(`${API}/saas/api-clients/scopes`, () => HttpResponse.json(scopes)),
    http.get(`${API}/core/legal-entities`, () => HttpResponse.json([])),
  );
  await changeLanguage('en');
});

describe('scopeLabel', () => {
  it('uses the UI language and falls back to the code', () => {
    expect(scopeLabel(scopes[0], 'employees:read', 'vi')).toBe('Đọc nhân viên');
    expect(scopeLabel(scopes[0], 'employees:read', 'en')).toBe('Read employees');
    expect(scopeLabel(undefined, 'x:read', 'en')).toBe('x:read');
  });
});

describe('ApiClientsPage', () => {
  it('lists clients with usage and never a secret', async () => {
    server.use(http.get(`${API}/saas/api-clients`, () => HttpResponse.json([view()])));
    renderPage(<ApiClientsPage />);
    expect(await screen.findByText('HRIS sync')).toBeInTheDocument();
    expect(screen.getByText('Read employees')).toBeInTheDocument();
    expect(screen.getByText('…Wxyz')).toBeInTheDocument();
    expect(screen.getByText('340')).toBeInTheDocument();
    expect(screen.getByText('Active')).toBeInTheDocument();
  });

  it('shows a Keycloak-held secret without any fragment (D-dev4-01)', async () => {
    server.use(http.get(`${API}/saas/api-clients`, () => HttpResponse.json([view({ secretLast4: null, credentialProvider: 'KEYCLOAK' })])));
    renderPage(<ApiClientsPage />);
    expect(await screen.findByText('Held in Keycloak')).toBeInTheDocument();
    expect(screen.queryByText(/…/)).not.toBeInTheDocument();
  });

  it('warns before personal data or pay scopes are granted (D-dev4-03)', async () => {
    server.use(http.get(`${API}/saas/api-clients`, () => HttpResponse.json([])));
    const user = userEvent.setup();
    renderPage(<ApiClientsPage />);
    await user.click(await screen.findByRole('button', { name: /New API client/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText(/Read employees/));
    expect(within(drawer).queryByTestId('sensitive-scope-warning')).not.toBeInTheDocument();
    await user.click(within(drawer).getByLabelText(/See personal data/));
    expect(await within(drawer).findByTestId('sensitive-scope-warning')).toHaveTextContent('personal_data:read');
  });

  it('creates an API key and shows the secret once', async () => {
    let sent: unknown = null;
    server.use(
      http.get(`${API}/saas/api-clients`, () => HttpResponse.json([])),
      http.post(`${API}/saas/api-clients`, async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json(
          { client: view(), clientId: 'yhk_0123456789abcdef01234567', secret: 'SECRET', apiKey: 'yhk_0123456789abcdef01234567.SECRET' },
          { status: 201 },
        );
      }),
    );
    const user = userEvent.setup();
    renderPage(<ApiClientsPage />);
    await user.click(await screen.findByRole('button', { name: /New API client/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Name'), 'HRIS sync');
    await user.click(within(drawer).getByLabelText(/Read employees/));
    await user.click(within(drawer).getByRole('button', { name: /Save/ }));
    expect(await screen.findByText('Copy the secret now')).toBeInTheDocument();
    expect(screen.getByTestId('issued-secret')).toHaveTextContent('yhk_0123456789abcdef01234567.SECRET');
    expect(sent).toMatchObject({ name: 'HRIS sync', kind: 'API_KEY', scopes: ['employees:read'], legalEntityIds: [] });
  });

  it('revokes with a reason', async () => {
    let reason: string | null = null;
    server.use(
      http.get(`${API}/saas/api-clients`, () => HttpResponse.json([view()])),
      http.post(`${API}/saas/api-clients/${ID}/revoke`, async ({ request }) => {
        reason = ((await request.json()) as { reason: string }).reason;
        return HttpResponse.json(view({ status: 'REVOKED', revokedAt: '2026-12-15T03:00:00Z' }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<ApiClientsPage />);
    await user.click(await screen.findByRole('button', { name: 'Revoke' }));
    const dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByLabelText('Reason'), 'contract ended');
    await user.click(within(dialog).getByRole('button', { name: 'Revoke' }));
    await waitFor(() => expect(reason).toBe('contract ended'));
  });

  it('hides the management buttons without the update permission', async () => {
    server.use(asMe(meSaas(P.API_CLIENT_VIEW)), http.get(`${API}/saas/api-clients`, () => HttpResponse.json([view()])));
    renderPage(<ApiClientsPage />);
    expect(await screen.findByText('HRIS sync')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New API client/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Revoke' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Usage' })).toBeInTheDocument();
  });
});

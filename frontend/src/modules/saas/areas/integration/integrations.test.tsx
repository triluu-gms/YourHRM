import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { Me } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { meSaas } from '../golive/testSupport';
import type { ConnectionView, Connector, RunView } from './api';
import { IntegrationsPage, parseInput } from './IntegrationsPage';

const asMe = (me: Me) => http.get(`${API}/core/me`, () => HttpResponse.json(me));
const CONN = '018f0000-0000-7000-8000-00000000e001';
const RUN = '018f0000-0000-7000-8000-00000000e101';

const misa: Connector = {
  code: 'misa-amis',
  category: 'ACCOUNTING',
  nameVi: 'MISA AMIS Kế toán',
  nameEn: 'MISA AMIS Accounting',
  vendor: 'MISA',
  stub: true,
  configFields: [{ name: 'companyCode', labelVi: 'Mã công ty', labelEn: 'Company code', required: true }],
  credentialFields: [
    { name: 'appId', labelVi: 'App ID', labelEn: 'App ID', required: true },
    { name: 'accessCode', labelVi: 'Mã truy cập', labelEn: 'Access code', required: true },
  ],
  operations: ['gl.push', 'ping'],
};
const conn: ConnectionView = {
  id: CONN,
  connectorCode: 'misa-amis',
  connectorName: 'MISA AMIS Accounting',
  stub: true,
  name: 'MISA HQ',
  config: { companyCode: 'HQ' },
  credentialFields: ['appId'],
  credentialsComplete: false,
  status: 'ACTIVE',
  alertOnFailure: true,
  createdAt: '2026-12-15T01:00:00Z',
};
const failed: RunView = {
  id: RUN,
  connectionId: CONN,
  operation: 'gl.push',
  status: 'FAILED',
  attempt: 1,
  trigger: 'MANUAL',
  request: { bankAccount: '****6789' },
  response: {},
  error: 'simulated failure',
  startedAt: '2026-12-15T02:00:00Z',
  retried: false,
};

beforeEach(async () => {
  server.use(
    asMe(meSaas(P.INTEGRATION_VIEW, P.INTEGRATION_UPDATE)),
    http.get(`${API}/saas/integrations/connectors`, () => HttpResponse.json([misa])),
    http.get(`${API}/saas/integrations/connections`, () => HttpResponse.json([conn])),
    http.get(`${API}/saas/integrations/runs`, () => HttpResponse.json([failed])),
  );
  await changeLanguage('en');
});

describe('parseInput', () => {
  it('accepts objects only', () => {
    expect(parseInput('')).toEqual({});
    expect(parseInput('{"a":1}')).toEqual({ a: 1 });
    expect(parseInput('[1]')).toBeNull();
    expect(parseInput('{oops')).toBeNull();
  });
});

describe('IntegrationsPage', () => {
  it('lists connections and creates one with the connector config fields', async () => {
    let sent: unknown = null;
    server.use(
      http.post(`${API}/saas/integrations/connections`, async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json(conn, { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<IntegrationsPage />);
    expect(await screen.findByText('MISA HQ')).toBeInTheDocument();
    expect(screen.getByText('Simulated')).toBeInTheDocument();
    expect(screen.getByText('Missing')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /New connection/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText('Connector'));
    await user.click(await screen.findByText('MISA AMIS Accounting (MISA)'));
    await user.type(within(drawer).getByLabelText('Name'), 'MISA branch');
    await user.type(await within(drawer).findByLabelText('Company code'), 'BR1');
    await user.click(within(drawer).getByRole('button', { name: /Save/ }));
    await waitFor(() => expect(sent).toMatchObject({ connectorCode: 'misa-amis', name: 'MISA branch', config: { companyCode: 'BR1' }, alertOnFailure: true }));
  });

  it('sends only the credentials that were typed, never shows stored ones', async () => {
    let sent: unknown = null;
    server.use(
      http.put(`${API}/saas/integrations/connections/${CONN}/credentials`, async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json({ ...conn, credentialFields: ['appId', 'accessCode'], credentialsComplete: true });
      }),
    );
    const user = userEvent.setup();
    renderPage(<IntegrationsPage />);
    await user.click(await screen.findByRole('button', { name: 'Credentials' }));
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByText('A value is stored.')).toBeInTheDocument();
    expect(within(drawer).getByLabelText('App ID')).toHaveValue('');
    await user.type(within(drawer).getByLabelText('Access code'), 's3cret');
    await user.click(within(drawer).getByRole('button', { name: /Save/ }));
    await waitFor(() => expect(sent).toEqual({ accessCode: 's3cret' }));
  });

  it('runs an operation with JSON input', async () => {
    let sent: unknown = null;
    server.use(
      http.post(`${API}/saas/integrations/connections/${CONN}/runs`, async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json({ ...failed, status: 'SUCCEEDED', error: null, externalRef: 'STUB-1' });
      }),
    );
    const user = userEvent.setup();
    renderPage(<IntegrationsPage />);
    await user.click(await screen.findByRole('button', { name: 'Run' }));
    const modal = await screen.findByRole('dialog');
    const input = within(modal).getByLabelText('Input (JSON)');
    await user.clear(input);
    await user.type(input, '{{"period":"2026-11"}');
    await user.click(within(modal).getByRole('button', { name: 'Run' }));
    await waitFor(() => expect(sent).toEqual({ operation: 'gl.push', input: { period: '2026-11' } }));
  });

  it('retries a failed run from the run log', async () => {
    let retried = false;
    server.use(
      http.post(`${API}/saas/integrations/runs/${RUN}/retry`, () => {
        retried = true;
        return HttpResponse.json({ ...failed, attempt: 2, status: 'SUCCEEDED' });
      }),
    );
    const user = userEvent.setup();
    renderPage(<IntegrationsPage />);
    await user.click(await screen.findByRole('tab', { name: 'Run log' }));
    expect(await screen.findByText('simulated failure')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(retried).toBe(true));
  });

  it('is read-only without the update permission', async () => {
    server.use(asMe(meSaas(P.INTEGRATION_VIEW)));
    renderPage(<IntegrationsPage />);
    expect(await screen.findByText('MISA HQ')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New connection/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Test' })).not.toBeInTheDocument();
  });
});

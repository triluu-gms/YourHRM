import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { meSaas } from '../privacy/testing';
import type { Sandbox } from './api';
import { SandboxPage } from './SandboxPage';

const T = '018f0000-0000-7000-8000-0000000000t1';

beforeEach(async () => {
  await changeLanguage('en');
  server.use(http.get(`${API}/core/me`, () => HttpResponse.json(meSaas())));
});

const sandbox = (over: Partial<Sandbox> = {}): Sandbox => ({
  id: '018f0000-0000-7000-8000-00000000s001',
  tenantId: T,
  sandboxTenantId: '018f0000-0000-7000-8000-00000000s0t1',
  sandboxSlug: 'acme-sbx-ab12',
  status: 'READY',
  maskPii: true,
  reason: 'Payroll configuration trial',
  requestedAt: '2026-12-10T02:00:00Z',
  completedAt: '2026-12-10T02:05:00Z',
  expiresAt: '2027-01-09T02:05:00Z',
  attempts: 1,
  copied: JSON.stringify({ 'core.org_unit': 12, 'hr.person': 120000 }),
  skipped: JSON.stringify({ 'hr.bank_account': 'NOT NULL ciphertext column account_no_enc' }),
  unmasked: JSON.stringify({ 'hr.special_status.status_type': 'constrained by a CHECK or a foreign key' }),
  error: null,
  ...over,
});

describe('SandboxPage', () => {
  it('requests a masked sandbox with a reason, and warns before an unmasked one', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/saas/sandboxes`, () => HttpResponse.json([])),
      http.post(`${API}/saas/sandboxes`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(sandbox({ status: 'REQUESTED', copied: null, skipped: null, expiresAt: null }), { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<SandboxPage />);
    await user.click(await screen.findByRole('button', { name: 'Request a sandbox' }));
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByText(/Encrypted data \(ID numbers, bank accounts…\) is not copied/)).toBeInTheDocument();
    const mask = within(drawer).getByRole('switch', { name: 'Mask personal data (recommended)' });
    expect(mask).toBeChecked();
    // turning masking off shows the warning; back on hides it
    await user.click(mask);
    expect(await within(drawer).findByText(/Not masked: names, dates of birth/)).toBeInTheDocument();
    expect(within(drawer).getByText(/Only the Tenant Owner or a Tenant Admin can do this/)).toBeInTheDocument();
    await user.click(mask);
    await waitFor(() => expect(within(drawer).queryByText(/Not masked/)).not.toBeInTheDocument());
    // the reason is required
    await user.click(within(drawer).getAllByRole('button', { name: 'Request a sandbox' }).at(-1)!);
    expect(await within(drawer).findByText('Please enter Reason')).toBeInTheDocument();
    expect(body).toBeUndefined();
    await user.type(within(drawer).getByLabelText('Reason'), 'Training');
    await user.click(within(drawer).getAllByRole('button', { name: 'Request a sandbox' }).at(-1)!);
    await waitFor(() => expect(body).toEqual({ maskPii: true, reason: 'Training' }));
  });

  it('shows what was copied and what was not, and allows one open sandbox only', async () => {
    server.use(http.get(`${API}/saas/sandboxes`, () => HttpResponse.json([sandbox()])));
    const user = userEvent.setup();
    renderPage(<SandboxPage />);
    expect(await screen.findByText('Payroll configuration trial')).toBeInTheDocument();
    expect(screen.getByText('Ready')).toBeInTheDocument();
    expect(screen.getByText('120.012')).toBeInTheDocument();
    expect(screen.getByText('The tenant already has a sandbox that has not ended.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Request a sandbox' })).toBeDisabled();

    await user.click(screen.getByRole('button', { name: 'Details' }));
    const drawer = await screen.findByRole('dialog', { name: 'Sandbox acme-sbx-ab12' });
    expect(within(drawer).getByText('hr.person')).toBeInTheDocument();
    expect(within(drawer).getByText('120.000')).toBeInTheDocument();
    expect(within(drawer).getByText('hr.bank_account')).toBeInTheDocument();
    expect(within(drawer).getByText('NOT NULL ciphertext column account_no_enc')).toBeInTheDocument();
    // the personal data the masked copy keeps as it is
    expect(within(drawer).getByText('Personal data not masked')).toBeInTheDocument();
    expect(within(drawer).getByText('hr.special_status.status_type')).toBeInTheDocument();
    expect(within(drawer).getByText('constrained by a CHECK or a foreign key')).toBeInTheDocument();
  });

  it('explains a refused request', async () => {
    server.use(
      http.get(`${API}/saas/sandboxes`, () => HttpResponse.json([sandbox({ status: 'EXPIRED' })])),
      http.post(`${API}/saas/sandboxes`, () => problem(409, 'sandbox-open', 'open')),
    );
    const user = userEvent.setup();
    renderPage(<SandboxPage />);
    expect(await screen.findByText('Ended')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Request a sandbox' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Reason'), 'Again');
    await user.click(within(drawer).getAllByRole('button', { name: 'Request a sandbox' }).at(-1)!);
    expect((await within(drawer).findAllByText('The tenant already has a sandbox that has not ended.')).length).toBeGreaterThan(0);
  });

  it('explains that only the owner or a tenant admin may turn masking off', async () => {
    server.use(
      http.get(`${API}/saas/sandboxes`, () => HttpResponse.json([])),
      http.post(`${API}/saas/sandboxes`, () => problem(403, 'unmask-owner-or-admin', 'no')),
    );
    const user = userEvent.setup();
    renderPage(<SandboxPage />);
    await user.click(await screen.findByRole('button', { name: 'Request a sandbox' }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('switch', { name: 'Mask personal data (recommended)' }));
    await user.type(within(drawer).getByLabelText('Reason'), 'Reconcile');
    await user.click(within(drawer).getAllByRole('button', { name: 'Request a sandbox' }).at(-1)!);
    expect(await within(drawer).findByText('Only the Tenant Owner or a Tenant Admin can request a sandbox without masking.')).toBeInTheDocument();
  });
});

import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { PlatformRoles as R } from '../../menu';
import type { TenantView } from './api';
import type { Footprint, PurgeRun, Sandbox, TenantExport } from './lifecycle/api';
import { OPERATOR_ID, operator, renderConsole, sessionHandler } from './testing';

const T1 = '018f0000-0000-7000-8000-0000000001a1';
const EXP = '018f0000-0000-7000-8000-0000000001e1';
const RUN = '018f0000-0000-7000-8000-0000000001f1';
const OTHER_OP = '018f0000-0000-7000-8000-0000000000b9';

const view: TenantView = {
  tenant: { id: T1, slug: 'acme', name: 'Acme Việt Nam', state: 'TERMINATED', suspensionMode: null, tier: 'SHARED', defaultLocale: 'vi-VN', timeZone: 'Asia/Ho_Chi_Minh', createdAt: '2026-01-01T00:00:00Z' },
  transitions: [],
} as unknown as TenantView;

const exp: TenantExport = {
  id: EXP,
  tenantId: T1,
  triggerType: 'CONTRACT_END',
  status: 'READY',
  requestedAt: '2026-09-01T02:00:00Z',
  dueAt: '2026-09-04T02:00:00Z',
  attempts: 1,
  rowCount: 5400,
  expiresAt: '2026-10-01T02:00:00Z',
  downloadCount: 0,
  hasPassphrase: true,
};

const footprint: Footprint = {
  tenant: { id: T1, slug: 'acme', state: 'TERMINATED', terminatedAt: '2026-09-01T00:00:00Z', purgeDueAt: '2026-11-30T00:00:00Z', retentionDays: null },
  purgeWindowOpen: true,
  legalHold: false,
  tables: [],
  purgeableRows: 5400,
  retainedRows: 12,
};

const run = (extra: Partial<PurgeRun> = {}): PurgeRun => ({
  id: RUN,
  tenantId: T1,
  status: 'PLANNED',
  reason: 'Retention ended',
  plannedBy: OTHER_OP,
  plannedAt: '2026-12-15T02:00:00Z',
  totalDeleted: 0,
  ...extra,
});

function handlers(runs: PurgeRun[]) {
  return [
    http.get(`${API}/platform/tenants/${T1}`, () => HttpResponse.json(view)),
    http.get(`${API}/platform/tenants/${T1}/exports`, () => HttpResponse.json([exp])),
    http.get(`${API}/platform/tenants/${T1}/legal-holds`, () => HttpResponse.json([])),
    http.get(`${API}/platform/tenants/${T1}/data-footprint`, () => HttpResponse.json(footprint)),
    http.get(`${API}/platform/tenants/${T1}/purge-runs`, () => HttpResponse.json(runs)),
  ];
}

describe('DataLifecycleTab', () => {
  it('hands the owner a download link with a reason and approves a purge planned by another operator', async () => {
    let linkBody: unknown;
    let approved = false;
    let approveBody: unknown;
    let opened = '';
    window.open = ((url: string) => {
      opened = url;
      return null;
    }) as typeof window.open;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      ...handlers([run()]),
      http.post(`${API}/platform/tenants/${T1}/exports/${EXP}/link`, async ({ request }) => {
        linkBody = await request.json();
        return HttpResponse.json({ url: 'https://files.test/x', fileName: 'x.enc', linkExpiresAt: '2026-12-15T02:05:00Z', decryptCommand: 'openssl' });
      }),
      http.post(`${API}/platform/tenants/${T1}/purge-runs/${RUN}/approve`, async ({ request }) => {
        approved = true;
        approveBody = await request.json();
        return HttpResponse.json(run({ status: 'RUNNING', approvedBy: OPERATOR_ID }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole(`/platform/tenants/${T1}?tab=lifecycle`);
    expect(await screen.findByText('Contract end')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Issue download link' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Reason'), 'Owner cannot sign in: ticket 42');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(linkBody).toEqual({ reason: 'Owner cannot sign in: ticket 42' }));
    expect(opened).toBe('https://files.test/x');

    expect(await screen.findByText('Open')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Approve and run' }));
    const approveModal = await screen.findByRole('dialog', { name: 'Approve and run the purge' });
    await user.type(within(approveModal).getByLabelText('Change ticket of the purge window'), 'CHG-118');
    await user.click(within(approveModal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(approved).toBe(true));
    expect(approveBody).toEqual({ ticket: 'CHG-118' });
  });

  it('does not offer approval to the operator who planned the purge', async () => {
    server.use(sessionHandler(operator([R.PLATFORM_OPS])), ...handlers([run({ plannedBy: OPERATOR_ID })]));
    await changeLanguage('en');
    renderConsole(`/platform/tenants/${T1}?tab=lifecycle`);
    expect(await screen.findByText('Awaiting a second operator')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Approve and run' })).not.toBeInTheDocument();
  });

  it('shows why planning the purge is refused', async () => {
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      ...handlers([]),
      http.post(`${API}/platform/tenants/${T1}/purge-runs`, () => problem(409, 'retention-not-ended', 'retention period not over')),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole(`/platform/tenants/${T1}?tab=lifecycle`);
    await user.click(await screen.findByRole('button', { name: 'Plan purge' }));
    const modal = await screen.findByRole('dialog');
    expect(within(modal).getByText(/cannot be undone/)).toBeInTheDocument();
    await user.type(within(modal).getByLabelText('Reason'), 'T-1');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    expect(await within(modal).findByText(/retention/i)).toBeInTheDocument();
  });

  it('shows exports and holds but no purge to a commercial admin', async () => {
    server.use(sessionHandler(operator([R.COMMERCIAL_ADMIN])), ...handlers([]));
    await changeLanguage('en');
    renderConsole(`/platform/tenants/${T1}?tab=lifecycle`);
    expect(await screen.findByText('Contract end')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Plan purge' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Issue download link' })).not.toBeInTheDocument();
    expect(screen.getByLabelText('Retention (days)')).toBeInTheDocument();
  });
});

describe('LifecycleOpsPage', () => {
  it('lists exports and purge runs of every tenant and runs the jobs', async () => {
    let ran = false;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/tenant-exports`, () => HttpResponse.json([exp])),
      http.get(`${API}/platform/purge-runs`, () => HttpResponse.json([run({ status: 'COMPLETED', totalDeleted: 5400 })])),
      http.post(`${API}/platform/ops/lifecycle/run`, () => {
        ran = true;
        return HttpResponse.json({ exports: 1, purges: 0 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/ops/lifecycle');
    expect(await screen.findByText('Completed')).toBeInTheDocument();
    expect(screen.getByText('Contract end')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Run lifecycle jobs now' }));
    await waitFor(() => expect(ran).toBe(true));
  });

  it('lists tenant sandboxes and ends a ready one with a reason', async () => {
    let ended: unknown;
    const sbx: Sandbox = {
      id: '018f0000-0000-7000-8000-00000000s001',
      tenantId: '018f0000-0000-7000-8000-0000000000a1',
      sandboxTenantId: '018f0000-0000-7000-8000-00000000s0t1',
      sandboxSlug: 'acme-sbx-ab12',
      status: 'READY',
      maskPii: true,
      reason: 'Training',
      requestedAt: '2026-12-10T02:00:00Z',
      expiresAt: '2027-01-09T02:05:00Z',
      attempts: 1,
      copied: JSON.stringify({ 'hr.person': 120, 'core.org_unit': 5 }),
      skipped: '{}',
    };
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/tenant-exports`, () => HttpResponse.json([])),
      http.get(`${API}/platform/purge-runs`, () => HttpResponse.json([])),
      http.get(`${API}/platform/sandboxes`, () => HttpResponse.json([sbx, { ...sbx, id: '018f0000-0000-7000-8000-00000000s002', status: 'EXPIRED', sandboxSlug: 'beta-sbx-cd34', copied: '{}' }])),
      http.post(`${API}/platform/sandboxes/:tenantId/:id/end`, async ({ request, params }) => {
        ended = { ...((await request.json()) as object), id: params.id };
        return HttpResponse.json({ ...sbx, status: 'EXPIRED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/ops/lifecycle');
    expect(await screen.findByText('acme-sbx-ab12')).toBeInTheDocument();
    expect(screen.getByText('125')).toBeInTheDocument();
    // only the ready sandbox can be ended
    expect(screen.getAllByRole('button', { name: 'End' })).toHaveLength(1);
    await user.click(screen.getByRole('button', { name: 'End' }));
    const modal = await screen.findByRole('dialog', { name: 'End the sandbox acme-sbx-ab12' });
    expect(within(modal).getByText(/no retention period/)).toBeInTheDocument();
    await user.type(within(modal).getByRole('textbox'), 'Training finished');
    await user.click(within(modal).getByRole('button', { name: 'End' }));
    await waitFor(() => expect(ended).toEqual({ reason: 'Training finished', id: sbx.id }));
  });

  it('shows which protected columns an export leaves out and whether finished exports are complete (BR-SAAS-018)', async () => {
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/tenant-exports`, () =>
        HttpResponse.json([
          { ...exp, complete: false, omittedColumns: ['hr.person.national_id_enc', 'hr.person.tax_code_enc'] },
          { ...exp, id: '018f0000-0000-7000-8000-0000000001e2', complete: true, omittedColumns: [] },
        ]),
      ),
      http.get(`${API}/platform/purge-runs`, () => HttpResponse.json([])),
      http.get(`${API}/platform/sandboxes`, () => HttpResponse.json([])),
      http.get(`${API}/platform/tenant-exports/coverage`, () =>
        HttpResponse.json({
          tables: 1,
          protectedColumns: 2,
          contributedColumns: 1,
          omittedColumns: 1,
          complete: false,
          contributors: ['vn.yourhrm.people.internal.PersonExportContributor'],
          coverage: [
            {
              table: 'hr.person',
              hasId: true,
              columns: [
                { name: 'national_id_enc', type: 'bytea', piiClass: 'P3', contributor: 'vn.yourhrm.people.internal.PersonExportContributor' },
                { name: 'tax_code_enc', type: 'bytea', piiClass: 'P3', contributor: null },
              ],
              excluded: [{ name: 'national_id_bidx', type: 'bytea', piiClass: null, reason: 'BLIND_INDEX', declaredBy: 'platform' }],
            },
            {
              table: 'pay.payslip_delivery_preference',
              hasId: true,
              columns: [],
              excluded: [
                { name: 'pdf_password_enc', type: 'bytea', piiClass: 'P3', reason: 'SUBJECT_SECRET', declaredBy: 'vn.yourhrm.payroll.PayExportContributors$Secrets' },
              ],
            },
          ],
          excludedColumns: 2,
          problems: [{ contributor: 'vn.yourhrm.pay.BankExport', table: 'pay.ghost', column: null, problem: 'UNKNOWN_TABLE' }],
        }),
      ),
    );
    await changeLanguage('en');
    renderConsole('/platform/ops/lifecycle');
    expect(await screen.findByText('2 columns missing')).toBeInTheDocument();
    expect(await screen.findByText('1/2 columns supplied by modules, 1 still left out')).toBeInTheDocument();
    expect(screen.getByText('PersonExportContributor')).toBeInTheDocument();
    expect(screen.getByText('tax_code_enc')).toBeInTheDocument();
    expect(screen.getByText('Left out')).toBeInTheDocument();
    expect(screen.getByText('Misdeclared contributors (1)')).toBeInTheDocument();
    expect(screen.getByText(/BankExport: pay.ghost — UNKNOWN_TABLE/)).toBeInTheDocument();
    expect(screen.getByText('Complete')).toBeInTheDocument();
    // SAAS-P2C-01/02: excluded by design, listed apart with the reason and who declared it
    expect(screen.getByText('Excluded by design (2)')).toBeInTheDocument();
    expect(screen.getByText('national_id_bidx')).toBeInTheDocument();
    expect(screen.getByText('Blind index')).toBeInTheDocument();
    expect(screen.getByText('platform')).toBeInTheDocument();
    expect(screen.getByText("Subject's secret")).toBeInTheDocument();
    expect(screen.getByText('PayExportContributors$Secrets')).toBeInTheDocument();
  });
});

import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { SaasPermissions as P } from '../../permissions';
import type { AccessLogEntry, GrantView } from './api';
import { SupportGrantsPage } from './SupportGrantsPage';
import { OperatorAccessLogPage } from './OperatorAccessLogPage';
import { meSaas } from './testing';

const OP = '018f0000-0000-7000-8000-00000000c001';

const grant = (extra: Partial<GrantView> = {}): GrantView => ({
  id: 'g1',
  tenantId: 't1',
  operatorId: OP,
  operatorName: 'Lê Hỗ Trợ',
  ticketRef: 'SUP-101',
  modules: ['pay'],
  accessMode: 'READ',
  includesSensitive: false,
  reason: 'Payslip totals',
  requestedHours: 24,
  status: 'ACTIVE',
  validFrom: '2026-12-08T02:00:00Z',
  validTo: '2026-12-09T02:00:00Z',
  createdAt: '2026-12-08T01:00:00Z',
  sessionSummary: null,
  ...extra,
});

const entry = (extra: Partial<AccessLogEntry> = {}): AccessLogEntry => ({
  id: 'e1',
  occurredAt: '2026-12-08T03:00:00Z',
  operatorId: OP,
  operatorName: 'Lê Hỗ Trợ',
  accessType: 'SUPPORT_SESSION',
  supportGrantId: 'g1',
  ticketRef: 'SUP-101',
  reason: 'Payslip totals',
  action: 'VIEW',
  modules: ['pay'],
  objectType: 'http_request',
  detail: { method: 'GET', path: '/api/v1/payroll/runs' },
  clientIp: '10.1.1.1',
  ...extra,
});

beforeEach(async () => {
  await changeLanguage('en');
  server.use(http.get(`${API}/core/me`, () => HttpResponse.json(meSaas())));
});

describe('SupportGrantsPage', () => {
  it('lists grants, links to the workflow inbox for approval, and revokes an active grant', async () => {
    let revoked = false;
    server.use(
      http.get(`${API}/saas/support-grants`, () =>
        HttpResponse.json([grant(), grant({ id: 'g2', ticketRef: 'SUP-102', status: 'REQUESTED', validFrom: null, validTo: null })]),
      ),
      http.post(`${API}/saas/support-grants/g1/revoke`, () => {
        revoked = true;
        return HttpResponse.json(grant({ status: 'REVOKED', endReason: 'REVOKED_BY_TENANT' }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<SupportGrantsPage />);
    expect(await screen.findByText('SUP-101')).toBeInTheDocument();
    expect(screen.getByText('1 request awaits approval')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Open the task inbox/ })).toHaveAttribute('href', '/core/workflow/tasks');
    const row = screen.getByText('SUP-101').closest('tr') as HTMLElement;
    const pendingRow = screen.getByText('SUP-102').closest('tr') as HTMLElement;
    expect(within(pendingRow).queryByRole('button', { name: 'Revoke' })).not.toBeInTheDocument();
    await user.click(within(row).getByRole('button', { name: 'Revoke' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(revoked).toBe(true));
  });

  it('shows the session summary of an ended grant and hides revoke without the permission', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meSaas(P.SUPPORT_GRANT_VIEW))),
      http.get(`${API}/saas/support-grants`, () =>
        HttpResponse.json([
          grant(),
          grant({ id: 'g3', ticketRef: 'SUP-099', status: 'EXPIRED', endReason: 'EXPIRED', sessionSummary: { requests: 12, views: 10, changes: 0, exports: 2, endReason: 'EXPIRED' } }),
        ]),
      ),
    );
    const user = userEvent.setup();
    renderPage(<SupportGrantsPage />);
    expect(await screen.findByText('SUP-099')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Revoke' })).not.toBeInTheDocument();
    const row = screen.getByText('SUP-099').closest('tr') as HTMLElement;
    await user.click(within(row).getByRole('button', { name: 'Details' }));
    expect(await screen.findByText('Session summary')).toBeInTheDocument();
    expect(screen.getByText('12')).toBeInTheDocument();
  });
});

describe('OperatorAccessLogPage', () => {
  it('lists the accesses, filters by action, shows session summaries and exports Excel in the UI language', async () => {
    const urls: string[] = [];
    let exportUrl = '';
    URL.createObjectURL = () => 'blob:x';
    URL.revokeObjectURL = () => {};
    server.use(
      http.get(`${API}/saas/support-grants`, () => HttpResponse.json([grant()])),
      http.get(`${API}/saas/operator-access-log`, ({ request }) => {
        urls.push(request.url);
        const action = new URL(request.url).searchParams.get('action');
        return HttpResponse.json(
          action === 'SESSION_END'
            ? [entry({ id: 'e9', action: 'SESSION_END', detail: { requests: 7, views: 5, changes: 1, exports: 1, endReason: 'REVOKED_BY_TENANT' } })]
            : [entry()],
        );
      }),
      http.get(`${API}/saas/operator-access-log/export`, ({ request }) => {
        exportUrl = request.url;
        return new HttpResponse(new Blob(['x']), { headers: { 'Content-Type': 'application/octet-stream' } });
      }),
    );
    const user = userEvent.setup();
    renderPage(<OperatorAccessLogPage />);
    expect(await screen.findByText('GET /api/v1/payroll/runs')).toBeInTheDocument();
    expect(urls.some((u) => u.includes('from='))).toBe(true);

    await user.click(screen.getByRole('tab', { name: 'Session summaries' }));
    expect(await screen.findByText('Revoked by the tenant')).toBeInTheDocument();
    expect(screen.getByText('7')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Export to Excel/ }));
    await waitFor(() => expect(exportUrl).toContain('lang=en'));
  });

  it('hides the export without the permission', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meSaas(P.OPERATOR_ACCESS_LOG_VIEW))),
      http.get(`${API}/saas/support-grants`, () => HttpResponse.json([])),
      http.get(`${API}/saas/operator-access-log`, () => HttpResponse.json([entry()])),
    );
    renderPage(<OperatorAccessLogPage />);
    expect(await screen.findByText('GET /api/v1/payroll/runs')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Export to Excel/ })).not.toBeInTheDocument();
  });
});

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meFixture, meWith } from '@/test/fixtures';
import type { Me } from '@/shared/auth';
import { changeLanguage } from '@/shared/i18n';
import type { AuditEvent, AuditFacets, AuditPage as AuditPageData } from './api';
import { AuditPage } from './AuditPage';
import { changeRows } from './AuditEventDrawer';
import { exportBlocker } from './AuditExportButton';
import { endOfDay, exportParams, searchParams, startOfDay } from './queries';

const E_UPDATE = '018f0000-0000-7000-8000-0000000004a1';
const E_LOGIN = '018f0000-0000-7000-8000-0000000004a2';
const RECORD = '018f0000-0000-7000-8000-0000000004b1';
const ACTOR = '018f0000-0000-7000-8000-0000000004c1';

const event = (over: Partial<AuditEvent>): AuditEvent => ({
  id: E_UPDATE,
  occurredAt: '2026-12-01T03:00:00Z',
  actorType: 'USER',
  actorId: ACTOR,
  actorLogin: 'hr.admin',
  action: 'UPDATE',
  module: 'hr',
  objectType: 'person',
  objectId: RECORD,
  channel: 'UI',
  clientIp: '10.0.0.5',
  userAgent: 'Firefox',
  correlationId: 'corr-1',
  sensitiveRead: false,
  chainSeq: 12,
  change: {
    display_name: { old: 'Nguyễn A', new: 'Nguyễn Văn A' },
    date_of_birth: { old: '<masked>', new: '<masked>', pii: 'P2' },
    national_id_enc: '<encrypted:changed>',
  },
  masked: true,
  ...over,
});

const events: AuditEvent[] = [
  event({}),
  event({
    id: E_LOGIN,
    action: 'LOGIN_FAILED',
    module: 'core',
    objectType: 'security',
    objectId: null,
    change: { source: 'IDENTITY_PROVIDER', error: 'invalid_user_credentials' },
    masked: false,
    chainSeq: null,
  }),
];

const page = (items: AuditEvent[], hasMore = false): AuditPageData => ({
  items,
  page: 0,
  size: 50,
  hasMore,
  from: '2026-11-01T00:00:00Z',
  to: '2026-12-01T00:00:00Z',
});

const facets: AuditFacets = {
  modules: [
    { module: 'core', objectTypes: ['security', 'role'] },
    { module: 'hr', objectTypes: ['person', 'employment'] },
  ],
  actions: ['LOGIN_FAILED', 'UPDATE'],
  from: '2026-11-01T00:00:00Z',
  to: '2026-12-01T00:00:00Z',
};

const withReportExport = (): Me => ({
  ...meFixture,
  permissions: [
    ...meFixture.permissions,
    { code: 'saas.report.export', scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }] },
  ],
});

function handlers(asked: URLSearchParams[] = []) {
  return [
    http.get(`${API}/core/audit/events`, ({ request }) => {
      asked.push(new URL(request.url).searchParams);
      return HttpResponse.json(page(events));
    }),
    http.get(`${API}/core/audit/facets`, () => HttpResponse.json(facets)),
    http.get(`${API}/core/users`, () => HttpResponse.json({ items: [], page: 0, size: 20, total: 0 })),
  ];
}

beforeEach(async () => {
  await changeLanguage('en');
  URL.createObjectURL = vi.fn(() => 'blob:x');
  URL.revokeObjectURL = vi.fn();
});
afterEach(() => vi.clearAllMocks());

describe('audit filters', () => {
  it('turns business dates into Vietnam-time instants and drops empty values', () => {
    expect(startOfDay('2026-12-01')).toBe('2026-11-30T17:00:00.000Z');
    expect(endOfDay('2026-12-01')).toBe('2026-12-01T17:00:00.000Z');
    expect(searchParams({ from: '2026-12-01', to: '2026-12-01', action: ' ', module: 'hr', security: true })).toEqual({
      from: '2026-11-30T17:00:00.000Z',
      to: '2026-12-01T17:00:00.000Z',
      module: 'hr',
      security: true,
    });
    // the report takes the dates as they are (inclusive end day)
    expect(exportParams({ from: '2026-12-01', to: '2026-12-02', objectId: RECORD, security: false })).toEqual({
      from: '2026-12-01',
      to: '2026-12-02',
      objectId: RECORD,
    });
  });

  it('splits a change into before/after, masked, encrypted and plain values', () => {
    const rows = changeRows(events[0]?.change);
    expect(rows.map((r) => [r.field, r.kind])).toEqual([
      ['date_of_birth', 'masked'],
      ['display_name', 'diff'],
      ['national_id_enc', 'encrypted'],
    ]);
    expect(rows[0]?.pii).toBe('P2');
    expect(changeRows({ source: 'IDENTITY_PROVIDER' })).toEqual([{ field: 'source', kind: 'value', value: 'IDENTITY_PROVIDER' }]);
  });

  it('explains why the export is unavailable', () => {
    expect(exportBlocker(false, { isLoading: false, error: null })).toBe('noPermission');
    expect(exportBlocker(true, { isLoading: true, error: null })).toBe('checking');
    expect(exportBlocker(true, { isLoading: false, error: new Error('404') })).toBe('notInCatalogue');
    expect(exportBlocker(true, { isLoading: false, error: null, data: { canExport: false } })).toBe('cannotExport');
    expect(exportBlocker(true, { isLoading: false, error: null, data: { canExport: true } })).toBeNull();
  });
});

describe('AuditPage', { timeout: 30000 }, () => {
  it('lists the events of the last 30 days and searches with the chosen filters', async () => {
    const asked: URLSearchParams[] = [];
    server.use(...handlers(asked));
    renderPage(<AuditPage />);

    expect((await screen.findAllByText('hr.admin', {}, { timeout: 10000 })).length).toBe(2);
    expect(screen.getAllByText('Updated').length).toBeGreaterThan(0);
    expect(screen.getAllByText('Sign-in failed').length).toBeGreaterThan(0);
    // masked values on the page → the hint
    expect(screen.getByText(/Some values are hidden/)).toBeInTheDocument();
    expect(asked[0]?.get('from')).toBeTruthy();
    expect(asked[0]?.get('to')).toBeTruthy();
    expect(asked[0]?.get('size')).toBe('50');

    await userEvent.click(screen.getByRole('switch'));
    await userEvent.click(screen.getByRole('button', { name: /Search/ }));
    await waitFor(() => expect(asked.at(-1)?.get('security')).toBe('true'));
  });

  it('opens an event with its before/after values, never showing masked values', async () => {
    server.use(...handlers());
    renderPage(<AuditPage />);
    await screen.findAllByText('hr.admin', {}, { timeout: 10000 });

    await userEvent.click(screen.getAllByRole('button', { name: 'Audit event' })[0] as HTMLElement);
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByText('Nguyễn A')).toBeInTheDocument();
    expect(within(drawer).getByText('Nguyễn Văn A')).toBeInTheDocument();
    expect(within(drawer).getAllByText('Hidden (P2)')).toHaveLength(2);
    expect(within(drawer).getByText('Changed (encrypted)')).toBeInTheDocument();
    expect(within(drawer).queryByText('<masked>')).not.toBeInTheDocument();
    expect(within(drawer).getByText(/Values of personal-data fields/)).toBeInTheDocument();
  });

  it('narrows to the history of a record from the event', async () => {
    const asked: URLSearchParams[] = [];
    server.use(...handlers(asked));
    renderPage(<AuditPage />);
    await screen.findAllByText('hr.admin', {}, { timeout: 10000 });

    await userEvent.click(screen.getAllByRole('button', { name: 'Audit event' })[0] as HTMLElement);
    await userEvent.click(await screen.findByRole('button', { name: /History of this record/ }));
    await waitFor(() => expect(asked.at(-1)?.get('objectId')).toBe(RECORD));
    // a record's history is not bounded to the last 30 days
    expect(asked.at(-1)?.get('from')).toBeNull();
    expect(asked.at(-1)?.get('module')).toBe('hr');
  });

  it('shows a problem of the search', async () => {
    server.use(
      ...handlers(),
      http.get(`${API}/core/audit/events`, () => problem(422, 'range-too-long')),
    );
    renderPage(<AuditPage />);
    expect(await screen.findByText(/at most 366 days/, {}, { timeout: 10000 })).toBeInTheDocument();
  });

  it('disables the export with the reason when the user may not export reports', async () => {
    server.use(...handlers(), http.get(`${API}/core/me`, () => HttpResponse.json(meWith('core.audit.view'))));
    renderPage(<AuditPage />);
    const button = await screen.findByRole('button', { name: /Export log: Downloading the log needs the report export permission/ });
    expect(button).toBeDisabled();
  });

  it('exports the current filters through the SaaS report framework', async () => {
    let body: { parameters: Record<string, unknown>; format: string; lang: string } | undefined;
    server.use(
      ...handlers(),
      http.get(`${API}/core/me`, () => HttpResponse.json(withReportExport())),
      http.get(`${API}/saas/reports/core.audit_log`, () =>
        HttpResponse.json({ report: { code: 'core.audit_log' }, parameters: [], columns: [], canExport: true }),
      ),
      http.post(`${API}/saas/reports/core.audit_log/export`, async ({ request }) => {
        body = (await request.json()) as typeof body;
        return new HttpResponse('x', {
          headers: { 'Content-Type': 'text/csv', 'Content-Disposition': 'attachment; filename="core-audit_log-20261201.csv"' },
        });
      }),
    );
    renderPage(<AuditPage />);
    await screen.findAllByText('hr.admin', {}, { timeout: 10000 });

    const exportButton = await screen.findByRole('button', { name: /Export log/ });
    await waitFor(() => expect(exportButton).toBeEnabled());
    await userEvent.click(exportButton);
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('radio', { name: 'CSV' }));
    await userEvent.click(within(dialog).getByRole('button', { name: /Download/ }));
    expect(await within(dialog).findByText(/Downloaded core-audit_log-20261201.csv/)).toBeInTheDocument();
    expect(body?.format).toBe('csv');
    expect(body?.lang).toBe('en');
    expect(body?.parameters.from).toMatch(/^\d{4}-\d{2}-\d{2}$/);
    expect(body?.parameters.to).toMatch(/^\d{4}-\d{2}-\d{2}$/);
  });

  it('tells when the export is refused by the report framework', async () => {
    server.use(
      ...handlers(),
      http.get(`${API}/core/me`, () => HttpResponse.json(withReportExport())),
      http.get(`${API}/saas/reports/core.audit_log`, () => problem(404, 'report-not-found')),
    );
    renderPage(<AuditPage />);
    const button = await screen.findByRole('button', { name: /Export log: The audit log report is not in your report catalogue/ });
    expect(button).toBeDisabled();
  });
});

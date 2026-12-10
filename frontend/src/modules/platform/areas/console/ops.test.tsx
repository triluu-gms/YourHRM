import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { PlatformRoles as R } from '../../menu';
import type { DeadJob, Notice, QuotaView, TenantToggles } from './api';
import { parseBundleFile } from './ops/TranslationsPage';
import { operator, renderConsole, sessionHandler } from './testing';

const T1 = '018f0000-0000-7000-8000-0000000001a1';
const T2 = '018f0000-0000-7000-8000-0000000001a2';
const J1 = '018f0000-0000-7000-8000-0000000002a1';

const dead: DeadJob = {
  tenantId: T1,
  id: J1,
  queue: 'events',
  jobType: 'bus.Deliver',
  attempts: 10,
  lastError: 'consumer failed: timeout',
  createdAt: '2026-12-01T01:00:00Z',
  finishedAt: '2026-12-01T02:00:00Z',
};

const jobHandlers = () => [
  http.get(`${API}/platform/ops/jobs/summary`, () =>
    HttpResponse.json([{ queue: 'events', jobType: 'bus.Deliver', state: 'DEAD', jobs: 1, oldest: '2026-12-01T01:00:00Z' }]),
  ),
  http.get(`${API}/platform/ops/jobs/dead`, () => HttpResponse.json([dead])),
];

describe('JobsPage', () => {
  it('shows the queue summary and replays a DEAD job with a reason', async () => {
    let body: unknown;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      ...jobHandlers(),
      http.post(`${API}/platform/ops/jobs/${T1}/${J1}/replay`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ tenantId: T1, jobId: J1, state: 'READY' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/ops/jobs');
    expect(await screen.findByText('consumer failed: timeout')).toBeInTheDocument();
    expect(screen.getAllByText('bus.Deliver').length).toBe(2);
    await user.click(screen.getByRole('button', { name: 'Replay' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Reason'), 'Consumer fixed in 1.4.2');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Consumer fixed in 1.4.2' }));
    expect(await screen.findByText('Job queued again')).toBeInTheDocument();
  });

  it('shows a job that is no longer DEAD', async () => {
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      ...jobHandlers(),
      http.post(`${API}/platform/ops/jobs/${T1}/${J1}/discard`, () => problem(409, 'job-not-dead', 'already replayed')),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/ops/jobs');
    await user.click(await screen.findByRole('button', { name: 'Discard' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Reason'), 'duplicate');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    expect(await within(modal).findByText('The job is no longer DEAD.')).toBeInTheDocument();
  });
});

const realmReport = (status: string, applied: string | null) => ({
  templateFingerprint: 'abcdef0123456789',
  realms: [
    { tenantId: T1, slug: 'acme', tenantState: 'ACTIVE', realm: 'yhrm-t-acme', status, appliedFingerprint: applied, enabled: true },
    { tenantId: T2, slug: 'gone', tenantState: 'TERMINATING', realm: 'yhrm-t-gone', status: 'UP_TO_DATE', appliedFingerprint: 'abcdef0123456789', enabled: false },
  ],
});

describe('MaintenancePage', () => {
  it('lists the dedicated identity realms and syncs one of them', async () => {
    let body: unknown;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/ops/identity-realms`, () => HttpResponse.json(realmReport('OUTDATED', '0000aaaa1111'))),
      http.post(`${API}/platform/ops/identity-realms/sync`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(realmReport('SYNCED', 'abcdef0123456789'));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/ops/maintenance');
    expect(await screen.findByText('yhrm-t-acme')).toBeInTheDocument();
    expect(screen.getByText('Outdated')).toBeInTheDocument();
    expect(screen.getAllByText('abcdef012345')).not.toHaveLength(0);
    expect(within(screen.getByText('yhrm-t-acme').closest('tr')!).getByText('Open')).toBeInTheDocument();
    expect(within(screen.getByText('yhrm-t-gone').closest('tr')!).getByText('Closed')).toBeInTheDocument();
    await user.click(within(screen.getByText('yhrm-t-acme').closest('tr')!).getByRole('button', { name: 'Force sync' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ tenantId: T1, force: true }));
    expect(await screen.findByText('1 synced, 0 failed')).toBeInTheDocument();
  });

  it('runs maintenance and shows the report', async () => {
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/ops/identity-realms`, () => HttpResponse.json({ templateFingerprint: 'x', realms: [] })),
      http.post(`${API}/platform/ops/maintenance`, () =>
        HttpResponse.json({ bus: [{ parent: 'saas.outbox', created: 3, dropped: 1, kept: 30 }], usagePartitionsCreated: 2, jobsPurged: 1234, errors: [] }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/ops/maintenance');
    await user.click(await screen.findByRole('button', { name: 'Run maintenance now' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('Every step succeeded')).toBeInTheDocument();
    expect(screen.getByText('saas.outbox')).toBeInTheDocument();
    expect(screen.getByText('1234')).toBeInTheDocument();
  });

  it('is closed to an operator without PLATFORM_OPS', async () => {
    server.use(sessionHandler(operator([R.COMMERCIAL_ADMIN])));
    await changeLanguage('en');
    renderConsole('/platform/ops/maintenance');
    expect(await screen.findByText('Not allowed')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Run maintenance now' })).not.toBeInTheDocument();
  });
});

describe('TenantOpsPage', () => {
  const toggles: TenantToggles = {
    tenantId: T1,
    ring: 'GENERAL',
    ringReason: null,
    toggles: [
      {
        key: 'pay.pit-2026',
        module: 'pay',
        descriptionVi: 'Biểu thuế 2026',
        descriptionEn: 'PIT 2026 table',
        rings: ['PILOT'],
        effectiveFrom: '2027-01-01',
        optInAllowed: true,
        optedIn: false,
        on: false,
        reason: 'OFF',
      },
    ],
  };
  const quotas: QuotaView[] = [
    { key: 'quota.concurrent_jobs', limit: 2, defaultLimit: 2, poolCapacity: 10, source: 'DEFAULT' },
    { key: 'quota.emails_per_minute', limit: 30, defaultLimit: 60, poolCapacity: 300, source: 'OPERATOR', reason: 'noisy tenant' },
  ];

  const handlers = () => [
    http.get(`${API}/platform/tenants`, () => HttpResponse.json([{ id: T1, slug: 'acme', name: 'Acme', state: 'ACTIVE' }])),
    http.get(`${API}/platform/ops/tenants/${T1}/toggles`, () => HttpResponse.json(toggles)),
    http.get(`${API}/platform/ops/tenants/${T1}/quotas`, () => HttpResponse.json(quotas)),
  ];

  it('moves a tenant to another ring and resets a quota, each with a reason', async () => {
    let ringBody: unknown;
    let quotaBody: unknown;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      ...handlers(),
      http.put(`${API}/platform/ops/tenants/${T1}/ring`, async ({ request }) => {
        ringBody = await request.json();
        return HttpResponse.json({ ...toggles, ring: 'PILOT', ringReason: 'pilot customer' });
      }),
      http.put(`${API}/platform/ops/tenants/${T1}/quotas/quota.emails_per_minute`, async ({ request }) => {
        quotaBody = await request.json();
        return HttpResponse.json([quotas[0], { ...quotas[1], limit: 60, source: 'DEFAULT', reason: null }]);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/ops/tenants');
    await user.click(await screen.findByRole('combobox', { name: 'Tenant' }));
    await user.click(await screen.findByTitle('Acme (acme)'));
    expect(await screen.findByText('pay.pit-2026')).toBeInTheDocument();
    expect(screen.getByText('E-mails per minute')).toBeInTheDocument();

    await user.click(screen.getByRole('combobox', { name: 'New ring' }));
    await user.click(await screen.findByTitle('Pilot'));
    await user.click(screen.getByRole('button', { name: 'Change ring' }));
    let modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Reason'), 'pilot customer');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(ringBody).toEqual({ ring: 'PILOT', reason: 'pilot customer' }));
    expect(await screen.findByText('The tenant is now in ring Pilot')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Reset to default' }));
    modal = (await screen.findByText(/Reset the quota E-mails per minute/)).closest('.ant-modal') as HTMLElement;
    await user.type(within(modal).getByLabelText('Reason'), 'back to normal');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(quotaBody).toEqual({ limit: null, reason: 'back to normal' }));
  });
});

describe('NoticesPage', () => {
  const draft: Notice = {
    id: 'n1',
    kind: 'MAINTENANCE',
    versionLabel: '1.5',
    titleVi: 'Bảo trì hệ thống',
    titleEn: 'System maintenance',
    bodyVi: 'Nội dung',
    bodyEn: 'Text',
    startsAt: '2026-12-26T15:00:00Z',
    endsAt: '2026-12-26T17:00:00Z',
    status: 'DRAFT',
    warnings: ['PAYROLL_PERIOD'],
  };

  it('publishes a maintenance notice only once its warnings are acknowledged', async () => {
    let body: unknown;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/ops/notices`, () => HttpResponse.json([draft])),
      http.post(`${API}/platform/ops/notices/n1/publish`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...draft, status: 'PUBLISHED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/ops/notices');
    expect(await screen.findByText('System maintenance')).toBeInTheDocument();
    expect(screen.getAllByText('Within the payroll days (25–5)').length).toBeGreaterThan(0);
    await user.click(screen.getByRole('button', { name: 'Publish' }));
    const modal = await screen.findByRole('dialog');
    const ok = within(modal).getByRole('button', { name: 'Publish' });
    expect(ok).toBeDisabled();
    await user.click(within(modal).getByRole('checkbox'));
    await user.click(ok);
    await waitFor(() => expect(body).toEqual({ shortNoticeReason: null, acknowledgeWarnings: true }));
  });

  it('asks for a short-notice reason when the lead time is too short', async () => {
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/ops/notices`, () => HttpResponse.json([{ ...draft, kind: 'RELEASE_NOTE', endsAt: null, warnings: [] }])),
      http.post(`${API}/platform/ops/notices/n1/publish`, () => problem(422, 'notice-too-late', 'Only 1 working day(s) ahead')),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/ops/notices');
    await user.click(await screen.findByRole('button', { name: 'Publish' }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('button', { name: 'Publish' }));
    expect(await within(modal).findByText(/enter a short-notice reason/)).toBeInTheDocument();
  });

  it('creates a draft release note in vi and en', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/ops/notices`, () => HttpResponse.json([])),
      http.post(`${API}/platform/ops/notices`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...draft, ...body, id: 'n2', status: 'DRAFT' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/ops/notices');
    await user.click(await screen.findByRole('button', { name: /New notice/ }));
    await user.type(await screen.findByLabelText('Title (Vietnamese)'), 'Phiên bản 1.5');
    await user.type(screen.getByLabelText('Title (English)'), 'Release 1.5');
    await user.type(screen.getByLabelText('Text (Vietnamese)'), 'Có gì mới');
    await user.type(screen.getByLabelText('Text (English)'), "What's new");
    const when = screen.getByLabelText('Release time');
    await user.click(when);
    await user.type(when, '20/12/2027 22:00{enter}');
    await user.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toMatchObject({ kind: 'RELEASE_NOTE', titleVi: 'Phiên bản 1.5', titleEn: 'Release 1.5', endsAt: null }));
    expect(String(body?.startsAt)).toMatch(/^2027-12-20T/);
  });

  it('hides the actions from an operator without PLATFORM_OPS (route closed)', async () => {
    server.use(sessionHandler(operator([R.SECURITY_OFFICER])));
    await changeLanguage('en');
    renderConsole('/platform/ops/notices');
    expect(await screen.findByText('Not allowed')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New notice/ })).not.toBeInTheDocument();
  });
});

describe('TranslationsPage', () => {
  it('parses exported bundles and bare arrays, and refuses other files', () => {
    expect(parseBundleFile(JSON.stringify({ module: 'saas', entries: [{ key: 'a', vi: 'A', en: 'A', reviewed: false }] }))).toEqual([
      { key: 'a', vi: 'A', en: 'A' },
    ]);
    expect(parseBundleFile('[{"key":"b","vi":"B"}]')).toEqual([{ key: 'b', vi: 'B', en: null }]);
    expect(() => parseBundleFile('{"x":1}')).toThrow();
    expect(() => parseBundleFile('not json')).toThrow();
  });

  it('exports a module bundle and imports a reviewed file', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/i18n/bundles/saas`, () =>
        HttpResponse.json({ module: 'saas', entries: [{ key: 'saas.notice.title', vi: 'Thông báo', en: 'Notice', reviewed: false }] }),
      ),
      http.post(`${API}/platform/i18n/bundles/saas`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ module: 'saas', stored: 1, errors: {} });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    const { container } = renderConsole('/platform/ops/translations');
    await user.click(await screen.findByRole('button', { name: 'Load bundle' }));
    expect(await screen.findByText('saas.notice.title')).toBeInTheDocument();
    const file = new File([JSON.stringify([{ key: 'saas.notice.title', vi: 'Thông báo mới', en: 'New notice' }])], 'review.json', {
      type: 'application/json',
    });
    const input = container.querySelector('input[type="file"]') as HTMLInputElement;
    await user.upload(input, file);
    expect(await screen.findByText('review.json: 1 entries ready to import')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Import' }));
    await waitFor(() =>
      expect(body).toEqual({ importRef: 'review.json', entries: [{ key: 'saas.notice.title', vi: 'Thông báo mới', en: 'New notice' }] }),
    );
    expect((await screen.findAllByText('1 entries stored')).length).toBeGreaterThan(0);
  });
});

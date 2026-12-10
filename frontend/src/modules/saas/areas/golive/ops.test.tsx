import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { Me } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { meSaas } from './testSupport';
import { progressPercent, valueText, type Notice, type TenantSettings, type TicketView } from './opsApi';
import { TenantSettingsPage } from './TenantSettingsPage';
import { JobsPage } from './JobsPage';
import { SupportTicketPage, SupportTicketsPage, remaining } from './SupportTicketsPage';
import { NoticesPage } from './NoticesPage';
import { FeatureTogglesPage } from './FeatureTogglesPage';
import { MailSettingsPage } from './MailSettingsPage';
import { ProvenancePage } from './ProvenancePage';

const ALL = Object.values(P);
const asMe = (me: Me) => http.get(`${API}/core/me`, () => HttpResponse.json(me));
const TICKET = '018f0000-0000-7000-8000-00000000f001';
const JOB = '018f0000-0000-7000-8000-00000000f101';

beforeEach(async () => {
  server.use(asMe(meSaas(...ALL)));
  await changeLanguage('en');
});

describe('helpers', () => {
  it('reads progress and values', () => {
    expect(progressPercent({ done: 3, total: 12 })).toBe(25);
    expect(progressPercent({ percent: 40 })).toBe(40);
    expect(progressPercent(0.5)).toBe(50);
    expect(progressPercent({ phase: 'x' })).toBeNull();
    expect(valueText({ a: 1 })).toBe('{"a":1}');
    expect(valueText(4960000)).toBe('4960000');
    expect(remaining('2026-01-01T02:00:00Z', Date.parse('2026-01-01T00:30:00Z'))).toEqual({ minutes: 90, overdue: false });
    expect(remaining('2026-01-01T00:00:00Z', Date.parse('2026-01-01T00:30:00Z'))).toEqual({ minutes: 30, overdue: true });
  });
});

describe('TenantSettingsPage', () => {
  const settings: TenantSettings = {
    defaultLocale: 'vi-VN',
    timeZone: 'Asia/Ho_Chi_Minh',
    dateFormat: 'dd/MM/yyyy',
    numberFormat: 'DOT_COMMA',
    currencyCode: 'VND',
    fiscalYearStartMonth: 1,
    weekStartDay: 1,
    version: 3,
  };

  it('saves the settings with the version', async () => {
    let body: Record<string, unknown> | undefined;
    let version: string | null = null;
    server.use(
      http.get(`${API}/saas/tenant/settings`, () => HttpResponse.json(settings)),
      http.put(`${API}/saas/tenant/settings`, async ({ request }) => {
        version = new URL(request.url).searchParams.get('version');
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...settings, version: 4, updatedAt: '2026-12-09T01:00:00Z' });
      }),
    );
    const user = userEvent.setup();
    renderPage(<TenantSettingsPage />);
    expect(await screen.findByText('Asia/Ho_Chi_Minh')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Save settings/ }));
    await waitFor(() => expect(version).toBe('3'));
    expect(body).toMatchObject({ defaultLocale: 'vi-VN', timeZone: 'Asia/Ho_Chi_Minh', weekStartDay: 1 });
    expect(await screen.findByText(/Last changed/)).toBeInTheDocument();
  });

  it('is read-only without the permission', async () => {
    server.use(asMe(meSaas(P.JOB_VIEW)), http.get(`${API}/saas/tenant/settings`, () => HttpResponse.json(settings)));
    renderPage(<TenantSettingsPage />);
    expect(await screen.findByText('Asia/Ho_Chi_Minh')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Save settings/ })).not.toBeInTheDocument();
  });
});

describe('JobsPage', () => {
  const jobs = {
    tenantState: 'ACTIVE',
    jobs: [
      { id: JOB, queue: 'mail', jobType: 'mail.Send', state: 'FAILED', attempts: 3, progress: null, lastError: 'SMTP 550', createdAt: '2026-12-09T01:00:00Z', pausedByTenantState: false, retryable: true, cancellable: true },
      { id: 'j2', queue: 'import', jobType: 'core.Import', state: 'RUNNING', attempts: 1, progress: { done: 5, total: 10 }, createdAt: '2026-12-09T01:00:00Z', pausedByTenantState: false, retryable: false, cancellable: false },
    ],
  };

  it('shows progress and retries a failed job', async () => {
    let retried = false;
    server.use(
      http.get(`${API}/saas/jobs`, () => HttpResponse.json(jobs)),
      http.post(`${API}/saas/jobs/${JOB}/retry`, () => {
        retried = true;
        return HttpResponse.json({ ...jobs.jobs[0], state: 'READY' });
      }),
    );
    const user = userEvent.setup();
    renderPage(<JobsPage />);
    expect(await screen.findByText('Send e-mail')).toBeInTheDocument();
    expect(screen.getByText('SMTP 550')).toBeInTheDocument();
    expect(screen.getByText('50%')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Retry/ }));
    await waitFor(() => expect(retried).toBe(true));
  });

  it('hides retry and cancel without the permission', async () => {
    server.use(asMe(meSaas(P.JOB_VIEW)), http.get(`${API}/saas/jobs`, () => HttpResponse.json(jobs)));
    renderPage(<JobsPage />);
    expect(await screen.findByText('Send e-mail')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Retry/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Cancel/ })).not.toBeInTheDocument();
  });
});

const ticket = (extra: Partial<TicketView['ticket']> = {}): TicketView => ({
  ticket: {
    tenantId: 't',
    id: TICKET,
    ticketNo: 'SUP-000042',
    severity: 'S2',
    moduleCode: 'pay',
    subject: 'Payslip totals wrong',
    description: 'Net pay differs',
    locale: 'en-US',
    status: 'IN_PROGRESS',
    createdAt: '2026-12-09T01:00:00Z',
    firstResponseDueAt: '2026-12-09T05:00:00Z',
    resolutionDueAt: '2026-12-10T01:00:00Z',
    firstResponseAt: '2026-12-09T02:00:00Z',
    ...extra,
  },
  firstResponseBreached: false,
  resolutionBreached: true,
  events: [{ id: 'e1', actorType: 'OPERATOR', kind: 'COMMENT', body: 'Looking into it', createdAt: '2026-12-09T02:00:00Z' }],
});

describe('SupportTicketsPage', () => {
  it('lists tickets with their SLA clock and opens a ticket with the context', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      http.get(`${API}/saas/support-tickets`, () => HttpResponse.json([ticket()])),
      http.post(`${API}/saas/support-tickets`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(ticket(), { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<SupportTicketsPage />);
    expect(await screen.findByText('SUP-000042')).toBeInTheDocument();
    expect(screen.getByText(/First response: met/)).toBeInTheDocument();
    expect(screen.getByText('S2 – High')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /New ticket/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Subject'), 'Cannot export');
    await user.type(within(drawer).getByLabelText('Description'), 'The export fails');
    await user.click(within(drawer).getByRole('button', { name: 'Send' }));
    await waitFor(() => expect(body).toMatchObject({ severity: 'S3', moduleCode: 'core', subject: 'Cannot export', locale: 'en-US' }));
    expect((body?.context as Record<string, string>).page).toBeDefined();
  });

  it('hides ticket creation without the permission', async () => {
    server.use(asMe(meSaas(P.SUPPORT_TICKET_VIEW)), http.get(`${API}/saas/support-tickets`, () => HttpResponse.json([])));
    renderPage(<SupportTicketsPage />);
    expect(await screen.findByText('No ticket.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New ticket/ })).not.toBeInTheDocument();
  });

  it('shows the conversation and adds a comment', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/saas/support-tickets/${TICKET}`, () => HttpResponse.json(ticket())),
      http.post(`${API}/saas/support-tickets/${TICKET}/comments`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(ticket());
      }),
    );
    const user = userEvent.setup();
    renderPage(<SupportTicketPage ticketId={TICKET} />);
    expect(await screen.findByText('Looking into it')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Add a comment'), 'Here is the file');
    await user.click(screen.getByRole('button', { name: /Send/ }));
    await waitFor(() => expect(body).toEqual({ body: 'Here is the file' }));
  });
});

describe('NoticesPage', () => {
  const future = new Date(Date.now() + 3 * 86_400_000).toISOString();
  const later = new Date(Date.now() + 3 * 86_400_000 + 3_600_000).toISOString();
  const notices: Notice[] = [
    { id: 'n1', kind: 'MAINTENANCE', titleVi: 'Bảo trì', titleEn: 'Database upgrade', bodyEn: 'One hour', startsAt: future, endsAt: later, status: 'PUBLISHED', warnings: ['PAYROLL_PERIOD'], createdAt: '2026-12-01T00:00:00Z' },
    { id: 'n2', kind: 'RELEASE', versionLabel: '1.4', titleVi: 'Phát hành', titleEn: 'Release 1.4', bodyEn: 'New reports', status: 'PUBLISHED', publishedAt: '2026-12-01T00:00:00Z', createdAt: '2026-12-01T00:00:00Z' },
  ];

  it('shows the maintenance banner with its warnings until acknowledged', async () => {
    let acked: string | undefined;
    server.use(
      http.get(`${API}/saas/notices`, () => HttpResponse.json(notices)),
      http.get(`${API}/saas/notices/acknowledged`, () => HttpResponse.json([])),
      http.post(`${API}/saas/notices/:id/acknowledge`, ({ params }) => {
        acked = params.id as string;
        return HttpResponse.json([params.id]);
      }),
    );
    const user = userEvent.setup();
    renderPage(<NoticesPage />);
    expect(await screen.findByText('Release 1.4')).toBeInTheDocument();
    expect(screen.getAllByText('During the payroll period (25th–5th)').length).toBe(2);
    const banner = screen.getByRole('alert');
    await user.click(within(banner).getByRole('button', { name: /Acknowledge/ }));
    await waitFor(() => expect(screen.queryByRole('alert')).not.toBeInTheDocument());
    expect(acked).toBe('n1');                               // kept on the server, for every device
    expect(screen.getByText('Acknowledged')).toBeInTheDocument();
  });
});

describe('FeatureTogglesPage', () => {
  const toggles = {
    tenantId: 't',
    ring: 'EARLY',
    toggles: [
      { key: 'pay.newPitRounding', module: 'payroll', descriptionVi: 'Làm tròn', descriptionEn: 'New PIT rounding', rings: ['PILOT'], effectiveFrom: '2027-01-01', optInAllowed: true, optedIn: false, on: false, reason: 'OFF' },
    ],
  };

  it('opts in early', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/saas/me/toggles`, () => HttpResponse.json(toggles)),
      http.put(`${API}/saas/me/toggles/pay.newPitRounding`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(toggles);
      }),
    );
    const user = userEvent.setup();
    renderPage(<FeatureTogglesPage />);
    expect(await screen.findByText('New PIT rounding')).toBeInTheDocument();
    expect(screen.getByText('Your tenant is in the early release ring.')).toBeInTheDocument();
    await user.click(screen.getByRole('switch', { name: 'Opt in to pay.newPitRounding' }));
    await waitFor(() => expect(body).toEqual({ optIn: true }));
  });

  it('disables the opt-in without the permission', async () => {
    server.use(asMe(meSaas(P.RELEASE_NOTICE_VIEW)), http.get(`${API}/saas/me/toggles`, () => HttpResponse.json(toggles)));
    renderPage(<FeatureTogglesPage />);
    expect(await screen.findByRole('switch', { name: 'Opt in to pay.newPitRounding' })).toBeDisabled();
  });
});

describe('MailSettingsPage', () => {
  it('saves the sender name and reply-to', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/saas/mail-settings`, () => HttpResponse.json({ displayName: null, replyTo: null, configured: false, from: 'no-reply@yourhrm.vn' })),
      http.put(`${API}/saas/mail-settings`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ displayName: 'HR Cty A', replyTo: 'hr@a.vn', configured: true, from: 'no-reply@yourhrm.vn' });
      }),
    );
    const user = userEvent.setup();
    renderPage(<MailSettingsPage />);
    expect(await screen.findByText(/Not set/)).toBeInTheDocument();
    await user.type(screen.getByLabelText('Sender name'), 'HR Cty A');
    await user.type(screen.getByLabelText('Reply-To address'), 'hr@a.vn');
    await user.click(screen.getByRole('button', { name: /Save/ }));
    await waitFor(() => expect(body).toEqual({ displayName: 'HR Cty A', replyTo: 'hr@a.vn' }));
  });

  it('hides saving without the permission', async () => {
    server.use(asMe(meSaas(P.MAIL_SETTINGS_VIEW)), http.get(`${API}/saas/mail-settings`, () => HttpResponse.json({ displayName: 'HR', configured: true, from: 'no-reply@yourhrm.vn' })));
    renderPage(<MailSettingsPage />);
    expect(await screen.findByDisplayValue('HR')).toBeDisabled();
    expect(screen.queryByRole('button', { name: /Save/ })).not.toBeInTheDocument();
  });
});

describe('ProvenancePage', () => {
  it('shows the values a result used and the history of a key', async () => {
    let params: URLSearchParams | undefined;
    server.use(
      http.get(`${API}/core/legal-entities`, () => HttpResponse.json([])),
      http.get(`${API}/core/locations`, () => HttpResponse.json([])),
      http.get(`${API}/saas/legal-parameters/provenance`, ({ request }) => {
        params = new URL(request.url).searchParams;
        return HttpResponse.json({
          packVersion: 7,
          packId: 'p7',
          packTitle: 'VN 2026',
          overrideVersion: 2,
          overrideStatus: 'ACTIVE',
          asOf: '2026-11-30',
          values: [
            { key: 'PIT.FAMILY_DEDUCTION.SELF', source: 'PACK', value: 15500000, statutoryValue: 15500000, statutoryFrom: '2026-01-01', legalRef: 'NQ 954/2020' },
            { key: 'SI.CAP_MULTIPLIER', source: 'OVERRIDE', value: 20, statutoryValue: 20, overrideLevel: 'LEGAL_ENTITY', justification: 'Group policy' },
          ],
        });
      }),
      http.get(`${API}/saas/legal-parameters/keys/:key/history`, () =>
        HttpResponse.json({ key: 'PIT.FAMILY_DEDUCTION.SELF', packs: [{ packVersion: 7, status: 'PUBLISHED', values: [{ validFrom: '2026-01-01', value: 15500000, legalRef: 'NQ 954/2020' }] }], overrides: [] }),
      ),
    );
    const user = userEvent.setup();
    renderPage(<ProvenancePage initial={{ packVersion: 7, asOf: '2026-11-30' }} />);
    expect(await screen.findByText('PIT.FAMILY_DEDUCTION.SELF')).toBeInTheDocument();
    expect(params?.get('packVersion')).toBe('7');
    expect(params?.get('asOf')).toBe('2026-11-30');
    expect(screen.getByText('Group policy')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Export CSV/ })).toBeEnabled();
    await user.click(screen.getAllByRole('button', { name: 'History' })[0]!);
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('Pack v7')).toBeInTheDocument();
  });
});

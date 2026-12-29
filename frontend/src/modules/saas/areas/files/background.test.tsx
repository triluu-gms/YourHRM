import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meFixture } from '@/test/fixtures';
import type { Me } from '@/shared/auth';
import { changeLanguage } from '@/shared/i18n';
import { SaasPermissions as P } from '../../permissions';
import type { BackgroundExport, ReportForm, ReportSchedule } from './api';
import { ReportPage } from './ReportPage';
import { BackgroundExportsPage } from './BackgroundExportsPage';
import { ReportSchedulesPage } from './ReportSchedulesPage';

const E1 = '018f0000-0000-7000-8000-0000000005e1';
const E2 = '018f0000-0000-7000-8000-0000000005e2';
const S1 = '018f0000-0000-7000-8000-0000000005s1';

const meWithSaas = (...codes: string[]): Me => ({
  ...meFixture,
  permissions: [
    ...meFixture.permissions,
    ...codes.map((code) => ({ code, scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }] })),
  ],
});
const asMe = (...codes: string[]) => http.get(`${API}/core/me`, () => HttpResponse.json(meWithSaas(...codes)));

const form: ReportForm = {
  report: { code: 'hr.employee_roster', module: 'hr', kind: 'REPORT', nameVi: 'Danh sách lao động', nameEn: 'Employee roster' },
  parameters: [{ name: 'asOf', type: 'DATE', required: true, labelVi: 'Tại ngày', labelEn: 'As of', options: [], defaultValue: '2026-11-30' }],
  columns: [{ key: 'employeeNo', labelVi: 'Mã', labelEn: 'Employee number', type: 'TEXT', sensitivity: 'NONE' }],
  canExport: true,
};

const exportRow = (over: Partial<BackgroundExport> = {}): BackgroundExport => ({
  id: E1,
  reportCode: 'hr.employee_roster',
  kind: 'REPORT',
  parameters: { asOf: '2026-11-30' },
  columns: [],
  format: 'xlsx',
  lang: 'en',
  status: 'READY',
  requestedAt: '2026-12-15T01:00:00Z',
  completedAt: '2026-12-15T01:02:00Z',
  fileName: 'roster.xlsx',
  rowCount: 120000,
  expiresAt: '2026-12-22T01:02:00Z',
  downloadCount: 0,
  ...over,
});

const schedule = (over: Partial<ReportSchedule> = {}): ReportSchedule => ({
  id: S1,
  name: 'Weekly roster',
  reportCode: 'hr.employee_roster',
  parameters: { asOf: '2026-11-30' },
  columns: [],
  format: 'xlsx',
  lang: 'en',
  frequency: 'WEEKLY',
  dayOfWeek: 1,
  dayOfMonth: null,
  runTime: '07:30:00',
  channel: 'EMAIL',
  active: true,
  nextRunAt: '2026-12-21T00:30:00Z',
  lastRunAt: '2026-12-14T00:30:00Z',
  lastStatus: 'READY',
  createdAt: '2026-12-01T00:00:00Z',
  ...over,
});

beforeEach(async () => {
  await changeLanguage('en');
});

describe('ReportPage background export and schedule', () => {
  it('offers the background export when the immediate one is too large, and queues it with the same request', async () => {
    let queued: unknown;
    server.use(
      asMe(...Object.values(P)),
      http.get(`${API}/saas/reports/hr.employee_roster`, () => HttpResponse.json(form)),
      http.post(`${API}/saas/reports/hr.employee_roster/export`, () =>
        problem(422, 'export-too-large', 'too many', { limit: 50000, background: true }),
      ),
      http.post(`${API}/saas/report-exports/reports/hr.employee_roster`, async ({ request }) => {
        queued = await request.json();
        return HttpResponse.json(exportRow({ status: 'QUEUED' }), { status: 202 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<ReportPage code="hr.employee_roster" />);
    await user.click(await screen.findByRole('button', { name: /Export file/ }));
    const alert = (await screen.findByText('The result has more than 50000 rows and cannot be exported.')).closest('[role="alert"]') as HTMLElement;
    expect(within(alert).getByText(/run it as a background export/)).toBeInTheDocument();
    await user.click(within(alert).getByRole('button', { name: /Export in background/ }));
    await waitFor(() => expect(queued).toEqual({ parameters: { asOf: '2026-11-30' }, format: 'xlsx', lang: 'en', columns: [] }));
    expect(await screen.findByText('Export queued')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'My exports' })).toHaveAttribute('href', '/saas/report-exports');
  });

  it('schedules the report with the parameters in use', async () => {
    let created: Record<string, unknown> | undefined;
    server.use(
      asMe(...Object.values(P)),
      http.get(`${API}/saas/reports/hr.employee_roster`, () => HttpResponse.json(form)),
      http.post(`${API}/saas/report-schedules`, async ({ request }) => {
        created = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(schedule(), { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<ReportPage code="hr.employee_roster" />);
    await user.click(await screen.findByRole('button', { name: /Schedule/ }));
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByLabelText('Name')).toHaveValue('Employee roster');
    await user.click(within(drawer).getByRole('button', { name: /Save schedule/ }));
    await waitFor(() =>
      expect(created).toMatchObject({
        name: 'Employee roster',
        reportCode: 'hr.employee_roster',
        parameters: { asOf: '2026-11-30' },
        frequency: 'WEEKLY',
        dayOfWeek: 1,
        dayOfMonth: null,
        runTime: '07:00',
        channel: 'IN_APP',
        active: true,
      }),
    );
  });

  it('schedules the report on payroll close of a legal entity', async () => {
    let created: Record<string, unknown> | undefined;
    server.use(
      asMe(...Object.values(P)),
      http.get(`${API}/saas/reports/hr.employee_roster`, () => HttpResponse.json(form)),
      http.get(`${API}/core/legal-entities`, () =>
        HttpResponse.json([{ id: '018f0000-0000-7000-8000-0000000000e1', code: 'LE1', current: { shortName: 'Công ty A' } }]),
      ),
      http.post(`${API}/saas/report-schedules`, async ({ request }) => {
        created = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(schedule({ frequency: 'ON_PAYROLL_CLOSE' }), { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<ReportPage code="hr.employee_roster" />);
    await user.click(await screen.findByRole('button', { name: /Schedule/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('combobox', { name: 'Frequency' }));
    await user.click(await screen.findByTitle('When payroll is closed'));
    expect(within(drawer).queryByLabelText('Time')).not.toBeInTheDocument();
    expect(within(drawer).getByText('Runs when a regular payroll run of this legal entity is approved')).toBeInTheDocument();
    await user.click(within(drawer).getByRole('combobox', { name: 'Legal entity' }));
    await user.click(await screen.findByTitle('Công ty A'));
    await user.click(within(drawer).getByRole('button', { name: /Save schedule/ }));
    await waitFor(() =>
      expect(created).toMatchObject({ frequency: 'ON_PAYROLL_CLOSE', legalEntityId: '018f0000-0000-7000-8000-0000000000e1', dayOfWeek: null, dayOfMonth: null }),
    );
  });

  it('hides scheduling without saas.report_schedule.update', async () => {
    server.use(asMe(P.REPORT_VIEW, P.REPORT_EXPORT), http.get(`${API}/saas/reports/hr.employee_roster`, () => HttpResponse.json(form)));
    renderPage(<ReportPage code="hr.employee_roster" />);
    expect(await screen.findByRole('button', { name: /Export in background/ })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Schedule/ })).not.toBeInTheDocument();
  });
});

describe('BackgroundExportsPage', () => {
  it('lists my exports and downloads a ready one through a signed link', async () => {
    let opened = '';
    window.open = ((url: string) => {
      opened = url;
      return null;
    }) as typeof window.open;
    server.use(
      asMe(...Object.values(P)),
      http.get(`${API}/saas/report-exports`, () =>
        HttpResponse.json([exportRow(), exportRow({ id: E2, status: 'FAILED', errorCode: 'forbidden', scheduleId: S1, fileName: null, rowCount: null })]),
      ),
      http.get(`${API}/saas/report-exports/${E1}/download`, () =>
        HttpResponse.json({ url: 'https://files.test/roster', fileName: 'roster.xlsx', linkExpiresAt: '2026-12-15T02:05:00Z' }),
      ),
    );
    const user = userEvent.setup();
    renderPage(<BackgroundExportsPage />);
    expect(await screen.findByText('120.000')).toBeInTheDocument();
    expect(screen.getByText('You no longer have the right to export this report')).toBeInTheDocument();
    expect(screen.getByText('Scheduled')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Download/ }));
    await waitFor(() => expect(opened).toBe('https://files.test/roster'));
  });
});

describe('ReportSchedulesPage', () => {
  it('shows when each schedule runs, pauses it and runs it now', async () => {
    let activeBody: unknown;
    let ran = false;
    server.use(
      asMe(...Object.values(P)),
      http.get(`${API}/saas/report-schedules`, () => HttpResponse.json([schedule()])),
      http.post(`${API}/saas/report-schedules/${S1}/active`, async ({ request }) => {
        activeBody = await request.json();
        return HttpResponse.json(schedule({ active: false, nextRunAt: null }));
      }),
      http.post(`${API}/saas/report-schedules/${S1}/run`, () => {
        ran = true;
        return HttpResponse.json(exportRow({ status: 'QUEUED', scheduleId: S1 }), { status: 202 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<ReportSchedulesPage />);
    expect(await screen.findByText('Every Monday at 07:30')).toBeInTheDocument();
    expect(screen.getByText('E-mail with link')).toBeInTheDocument();
    await user.click(screen.getByRole('switch', { name: 'Active' }));
    await waitFor(() => expect(activeBody).toEqual({ active: false }));
    await user.click(screen.getByRole('button', { name: 'Run now' }));
    await waitFor(() => expect(ran).toBe(true));
  });

  it('shows the server validation when an edit is refused', async () => {
    server.use(
      asMe(...Object.values(P)),
      http.get(`${API}/saas/report-schedules`, () => HttpResponse.json([schedule({ frequency: 'MONTHLY', dayOfWeek: null, dayOfMonth: 5 })])),
      http.put(`${API}/saas/report-schedules/${S1}`, () => problem(422, 'invalid-day-of-month', 'dayOfMonth is 1 .. 28')),
    );
    const user = userEvent.setup();
    renderPage(<ReportSchedulesPage />);
    expect(await screen.findByText('Day 5 of every month at 07:30')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Edit' }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('button', { name: /Save schedule/ }));
    expect(await within(drawer).findByText('The day of the month is 1 to 28')).toBeInTheDocument();
  });

  it('shows a schedule paused because its owner may no longer run the report', async () => {
    server.use(
      asMe(...Object.values(P)),
      http.get(`${API}/saas/report-schedules`, () =>
        HttpResponse.json([schedule({ active: false, nextRunAt: null, lastStatus: 'PAUSED_OWNER_INELIGIBLE', pausedReason: 'export-not-permitted', pausedAt: '2026-12-16T00:00:00Z' })]),
      ),
    );
    const user = userEvent.setup();
    renderPage(<ReportSchedulesPage />);
    expect(await screen.findByText('Paused: you may no longer run this report')).toBeInTheDocument();
    expect(screen.getByTestId('schedules-paused')).toHaveTextContent('They do not resume by themselves');
    expect(screen.getByRole('switch', { name: 'Active' })).not.toBeChecked();
    await user.hover(screen.getByText('Paused: you may no longer run this report'));
    expect(await screen.findByText('You may no longer export this report')).toBeInTheDocument();
  });
});

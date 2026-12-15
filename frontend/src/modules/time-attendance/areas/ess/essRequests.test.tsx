import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { meWith } from '@/test/fixtures';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { AttendancePermissions as P } from '../../permissions';
import type { MyDay, MyDayDetail, MyEmployment } from './api';
import type { MyOvertimeRequest } from './requestsApi';
import { MyTimesheetPage } from './MyTimesheetPage';
import { MyOvertimeRequestsPage } from './MyOvertimeRequestsPage';
import { attendanceMenu } from '../../menu';

const LE1 = '018f0000-0000-7000-8000-0000000000c1';
const EMP = '018f0000-0000-7000-8000-0000000000c2';
const WF = '018f0000-0000-7000-8000-0000000000c3';

const lookups = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE1, code: 'LE01', status: 'ACTIVE', current: { shortName: 'Demo VN' } }])),
  http.get(`${API}/attendance/me/employments`, () =>
    HttpResponse.json([
      { employmentId: EMP, legalEntityId: LE1, hireDate: '2024-01-02', terminationDate: null, status: 'ACTIVE', activeToday: true },
    ] satisfies MyEmployment[]),
  ),
];

const day: MyDay = {
  workDate: '2026-11-03',
  dayType: 'WORKDAY',
  dayTypeLabel: 'Working day',
  dayStatus: 'INCOMPLETE',
  dayStatusLabel: 'Incomplete',
  primaryCode: 'X',
  primaryCodeLabel: 'Present',
  codes: [],
  firstInAt: '2026-11-03T01:00:00Z',
  lastOutAt: null,
  scheduledHours: 8,
  workedHours: 0,
  lateMin: 0,
  earlyMin: 0,
  absentHours: 0,
  nightHours: 0,
  dayValue: 0,
  exceptions: [{ code: 'MISSING_OUT', label: 'Missing check-out', blocking: true }],
  manualOverride: false,
};

describe('ESS correction request (BR-ATT-036)', () => {
  it('requests a correction of a day with a file kept on the correction and attached to the approval request', async () => {
    let body: Record<string, unknown> | undefined;
    let uploaded = 0;
    let evidence = 0;
    let cited: Record<string, unknown> | undefined;
    const detail: MyDayDetail = { day, punches: [], corrections: [] };
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.ESS_VIEW, P.TIMESHEET_CORRECTION_REQUEST))),
      http.get(`${API}/attendance/me/timesheets`, () => HttpResponse.json([day])),
      http.get(`${API}/attendance/me/exceptions`, () => HttpResponse.json([day])),
      http.get(`${API}/attendance/me/punches`, () => HttpResponse.json([])),
      http.get(`${API}/attendance/me/timesheets/2026-11-03`, () => HttpResponse.json(detail)),
      http.get(`${API}/attendance/me/requestable-codes`, () =>
        HttpResponse.json([
          { code: 'CT', label: 'Business trip' },
          { code: 'WFH', label: 'Work from home' },
        ]),
      ),
      http.post(`${API}/attendance/me/timesheet-corrections`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ id: 'c1', workDate: '2026-11-03', correctionType: 'CODE_CHANGE', status: 'PENDING', workflowInstanceId: WF }, { status: 201 });
      }),
      // first stored as correction evidence of my employment (kept on the correction for HR / payroll)
      // (the multipart body is not read: request.formData() aborts under Node 24 + jsdom, see the other upload tests)
      http.post(`${API}/core/documents`, () => {
        evidence++;
        return HttpResponse.json({ id: 'e1', status: 'PENDING_SCAN' }, { status: 201 });
      }),
      http.post(`${API}/core/workflow/instances/${WF}/attachments`, () => {
        uploaded++;
        return HttpResponse.json({ id: 'd1' }, { status: 201 });
      }),
      http.post(`${API}/core/workflow/instances/${WF}/actions`, async ({ request }) => {
        cited = (await request.json()) as Record<string, unknown>;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyTimesheetPage />);

    await user.click(await screen.findByRole('button', { name: /03\/11\/2026/ }));
    const dayDrawer = await screen.findByRole('dialog');
    await user.click(await within(dayDrawer).findByRole('button', { name: 'Request correction' }));
    const form = (await screen.findAllByRole('dialog')).at(-1) as HTMLElement;
    expect(within(form).getByText('Correct 03/11/2026')).toBeInTheDocument();

    await user.click(within(form).getByLabelText('What is wrong'));
    await user.click(await screen.findByText('Business trip / work from home'));
    await user.click(await within(form).findByLabelText('Requested code'));
    await user.click(await screen.findByText('CT – Business trip'));
    await user.type(within(form).getByLabelText('Reason'), 'Visited the Hải Phòng plant');
    await user.upload(form.querySelector('input[type="file"]') as HTMLInputElement, new File(['%PDF-1.4'], 'giay-cong-tac.pdf', { type: 'application/pdf' }));
    expect(within(form).getByText('giay-cong-tac.pdf')).toBeInTheDocument();
    await user.click(within(form).getByRole('button', { name: 'Send request' }));

    await waitFor(() => expect(cited).toBeDefined());
    expect(body).toMatchObject({
      workDate: '2026-11-03',
      correctionType: 'CODE_CHANGE',
      requestedCode: 'CT',
      requestedIn: null,
      requestedOut: null,
      reasonText: 'Visited the Hải Phòng plant',
      attachmentDocumentIds: ['e1'],
    });
    expect(evidence).toBe(1);
    expect(uploaded).toBe(1);
    expect(cited).toEqual({ action: 'COMMENT', comment: 'Visited the Hải Phòng plant', attachmentIds: ['d1'] });
    expect(await screen.findByText('Correction request sent for approval.')).toBeInTheDocument();
  }, 40_000);

  it('hides the request button without att.timesheet_correction.request', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.ESS_VIEW))),
      http.get(`${API}/attendance/me/timesheets`, () => HttpResponse.json([day])),
      http.get(`${API}/attendance/me/exceptions`, () => HttpResponse.json([])),
      http.get(`${API}/attendance/me/punches`, () => HttpResponse.json([])),
      http.get(`${API}/attendance/me/timesheets/2026-11-03`, () => HttpResponse.json({ day, punches: [], corrections: [] })),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyTimesheetPage />);
    await user.click(await screen.findByRole('button', { name: /03\/11\/2026/ }));
    const dayDrawer = await screen.findByRole('dialog');
    expect(await within(dayDrawer).findByText('Missing check-out')).toBeInTheDocument();
    expect(within(dayDrawer).queryByRole('button', { name: 'Request correction' })).not.toBeInTheDocument();
  }, 20_000);
});

const ot = (over: Partial<MyOvertimeRequest>): MyOvertimeRequest => ({
  id: 'o1',
  employmentId: EMP,
  workDate: '2026-12-21',
  plannedStartAt: '2026-12-21T10:30:00Z',
  plannedEndAt: '2026-12-21T13:30:00Z',
  plannedMinutes: 180,
  reason: 'Urgent order',
  status: 'DRAFT',
  employeeConsent: false,
  consentMethod: null,
  consentAt: null,
  workflowInstanceId: null,
  decidedAt: null,
  ...over,
});

describe('MyOvertimeRequestsPage (BR-ATT-040)', () => {
  it('confirms consent to planned overtime and declines another one', async () => {
    let consented = '';
    let declined: { id: string; reason?: string } | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.ESS_VIEW, P.OVERTIME_REQUEST, P.OVERTIME_CONSENT))),
      http.get(`${API}/attendance/me/overtime-requests`, () =>
        HttpResponse.json([
          ot({}),
          ot({ id: 'o2', workDate: '2026-12-22', reason: 'Inventory', plannedStartAt: '2026-12-22T10:30:00Z', plannedEndAt: '2026-12-22T11:30:00Z', plannedMinutes: 60 }),
          ot({ id: 'o3', workDate: '2026-12-10', status: 'APPROVED', employeeConsent: true, consentMethod: 'ESS', reason: 'Done' }),
        ]),
      ),
      http.post(`${API}/attendance/me/overtime-requests/:id/consent`, ({ params }) => {
        consented = String(params.id);
        return HttpResponse.json({ request: ot({ status: 'PENDING', employeeConsent: true, consentMethod: 'ESS' }), submitted: true, findings: [] });
      }),
      http.post(`${API}/attendance/me/overtime-requests/:id/decline`, async ({ params, request }) => {
        declined = { id: String(params.id), ...((await request.json()) as { reason?: string }) };
        return HttpResponse.json(ot({ id: 'o2', status: 'CANCELLED' }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyOvertimeRequestsPage />);

    expect(await screen.findByText('2 overtime requests wait for your consent')).toBeInTheDocument();
    expect(screen.getByText('Given (by you)')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Register overtime/ })).toBeInTheDocument();

    const first = screen.getByText('Urgent order').closest('tr') as HTMLElement;
    await user.click(within(first).getByRole('button', { name: /I agree/ }));
    await user.click(await screen.findByRole('button', { name: 'OK' }));
    await waitFor(() => expect(consented).toBe('o1'));
    expect(await screen.findByText('Your consent is recorded and the request went to approval.')).toBeInTheDocument();

    const second = screen.getByText('Inventory').closest('tr') as HTMLElement;
    await user.click(within(second).getByRole('button', { name: /Decline/ }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Reason (optional)'), 'Family matter');
    await user.click(within(modal).getByRole('button', { name: 'Decline' }));
    await waitFor(() => expect(declined).toEqual({ id: 'o2', reason: 'Family matter' }));
  }, 40_000);

  it('tells the employee when the consent is kept but a cap blocks the submit', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.ESS_VIEW, P.OVERTIME_CONSENT))),
      http.get(`${API}/attendance/me/overtime-requests`, () => HttpResponse.json([ot({})])),
      http.post(`${API}/attendance/me/overtime-requests/o1/consent`, () =>
        HttpResponse.json({
          request: ot({ employeeConsent: true, consentMethod: 'ESS' }),
          submitted: false,
          findings: [{ code: 'ot-cap-month-exceeded', severity: 'BLOCK', message: 'Overtime exceeds the monthly cap of 40 h' }],
        }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyOvertimeRequestsPage />);
    await user.click(await screen.findByRole('button', { name: /I agree/ }));
    await user.click(await screen.findByRole('button', { name: 'OK' }));
    expect(
      await screen.findByText('Your consent is recorded. The request stays with your manager because: Overtime exceeds the monthly cap.'),
    ).toBeInTheDocument();
    // without att.overtime.request there is no self-registration
    expect(screen.queryByRole('button', { name: /Register overtime/ })).not.toBeInTheDocument();
  }, 30_000);

  it('registers overtime and shows why the caps refuse it', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.ESS_VIEW, P.OVERTIME_REQUEST, P.OVERTIME_CONSENT))),
      http.get(`${API}/attendance/me/overtime-requests`, () => HttpResponse.json([])),
      http.post(`${API}/attendance/me/overtime-requests`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return problem(422, 'ot-cap-month-exceeded', 'Overtime exceeds the monthly cap of 40 h by 60 min', {
          findings: [
            { code: 'ot-cap-month-exceeded', severity: 'BLOCK', message: 'Overtime exceeds the monthly cap of 40 h by 60 min' },
            { code: 'ot-cap-year-warning', severity: 'WARN', message: 'Overtime reaches 90 % of the yearly cap' },
          ],
        });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyOvertimeRequestsPage />);
    await user.click(await screen.findByRole('button', { name: /Register overtime/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Work date'), '21/12/2026{Enter}');
    await user.type(within(drawer).getByLabelText('From'), '17:30{Enter}');
    await user.type(within(drawer).getByLabelText('To'), '20:30{Enter}');
    await user.type(within(drawer).getByLabelText('Reason'), 'Urgent order');
    await user.click(within(drawer).getByRole('button', { name: 'Send for approval' }));

    await waitFor(() => expect(body).toEqual({ workDate: '2026-12-21', startTime: '17:30', endTime: '20:30', reason: 'Urgent order' }));
    expect(await within(drawer).findAllByText('Overtime exceeds the monthly cap.')).not.toHaveLength(0);
    expect(within(drawer).getByText('Overtime is close to the annual cap.')).toBeInTheDocument();
  }, 40_000);
});

describe('ESS menu', () => {
  it('offers my corrections and my overtime requests to ESS users', () => {
    const ess = attendanceMenu.find((g) => g.key === 'att-ess')?.children ?? [];
    expect(ess).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ path: '/attendance/me/corrections', permissions: [P.ESS_VIEW] }),
        expect.objectContaining({ path: '/attendance/me/overtime-requests', permissions: [P.ESS_VIEW] }),
      ]),
    );
  });
});

describe('ESS my timesheet: hourly leave (ATT-061)', () => {
  it('shows the hours of approved hourly leave on the day and in its detail', async () => {
    const leaveDay: MyDay = {
      ...day,
      dayStatus: 'PRESENT',
      dayStatusLabel: 'Present',
      exceptions: [],
      codes: [
        { code: 'R', label: 'Personal leave', quantity: 0.25, hours: 2 },
        { code: 'X', label: 'Present', quantity: 0.75, hours: null },
      ],
    };
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.ESS_VIEW))),
      http.get(`${API}/attendance/me/timesheets`, () => HttpResponse.json([leaveDay])),
      http.get(`${API}/attendance/me/exceptions`, () => HttpResponse.json([])),
      http.get(`${API}/attendance/me/punches`, () => HttpResponse.json([])),
      http.get(`${API}/attendance/me/timesheets/2026-11-03`, () =>
        HttpResponse.json({ day: leaveDay, punches: [], corrections: [] } satisfies MyDayDetail),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyTimesheetPage />);
    expect(await screen.findByRole('columnheader', { name: 'Hourly leave' })).toBeInTheDocument();
    expect(await screen.findByText('R 2 h')).toBeInTheDocument();
    expect(screen.queryByText(/^X .* h$/)).not.toBeInTheDocument();

    await user.click(await screen.findByRole('button', { name: /03\/11\/2026/ }));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByRole('columnheader', { name: 'Hours' })).toBeInTheDocument();
    expect(within(drawer).getByText('Personal leave')).toBeInTheDocument();
  }, 30_000);
});

import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { Dashboard, MyPeriod, SignoffView, TeamCalendar } from './api';
import { MssDashboardPage } from './MssDashboardPage';
import { TeamCalendarPage } from './TeamCalendarPage';
import { MyTimesheetConfirmationPage } from './MyTimesheetConfirmationPage';
import { SignoffPage } from './SignoffPage';

const EMP = '018f0000-0000-7000-8000-0000000000e1';
const EMP2 = '018f0000-0000-7000-8000-0000000000e2';
const OU = '018f0000-0000-7000-8000-0000000000c1';
const PERIOD = '018f0000-0000-7000-8000-0000000000d1';

const lookups = [
  http.get(`${API}/core/org-units`, () => HttpResponse.json([{ id: OU, code: 'KD', nameVi: 'Phòng Kinh doanh', nameEn: 'Sales', depth: 0 }])),
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([])),
  http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [], total: 0, page: 0, size: 20 })),
];

const dashboard: Dashboard = {
  date: '2026-12-23',
  counts: { PRESENT: 1, LATE: 1, ABSENT: 0, NOT_YET: 0, ON_LEAVE: 0, ON_TRIP: 0, WFH: 0, OFF: 0 },
  members: [
    {
      employmentId: EMP,
      employeeNo: 'NV0001',
      fullName: 'Nguyễn Văn An',
      orgUnitId: OU,
      status: 'LATE',
      firstIn: '08:30:00',
      shiftStart: '08:00:00',
      otMonthMin: 2280,
      otMonthCapMin: 2400,
      otLevel: 'WARN',
    },
    { employmentId: EMP2, employeeNo: 'NV0002', fullName: 'Trần Thị Bình', orgUnitId: OU, status: 'PRESENT', firstIn: '07:55:00' },
  ],
  pendingCounts: { LEAVE: 1, OVERTIME: 0, CORRECTION: 0, TRIP: 0, WFH: 0 },
  pending: [{ kind: 'LEAVE', id: 'l1', employmentId: EMP2, date: '2026-12-28', workflowInstanceId: null }],
  otWarnings: 1,
  otExceeded: 0,
};

describe('MssDashboardPage', () => {
  it('shows who is late, the pending approvals and overtime warnings (EN)', async () => {
    server.use(...lookups, http.get(`${API}/attendance/mss/dashboard`, () => HttpResponse.json(dashboard)));
    await changeLanguage('en');
    renderPage(<MssDashboardPage />);
    expect(await screen.findByText('Nguyễn Văn An', { exact: false })).toBeInTheDocument();
    expect(screen.getAllByText('Late').length).toBeGreaterThan(0);
    expect(screen.getByText('08:30')).toBeInTheDocument();
    expect(screen.getByText('38:00 / 40:00')).toBeInTheDocument();
    expect(screen.getByText('1 employee close to an overtime cap')).toBeInTheDocument();
    expect(screen.getByText('Leave: 1')).toBeInTheDocument();
  });

  it('is translated to Vietnamese', async () => {
    server.use(...lookups, http.get(`${API}/attendance/mss/dashboard`, () => HttpResponse.json(dashboard)));
    await changeLanguage('vi');
    renderPage(<MssDashboardPage />);
    expect(await screen.findByText('Chấm công của nhóm hôm nay')).toBeInTheDocument();
    expect((await screen.findAllByText('Đi muộn')).length).toBeGreaterThan(0);
  });
});

describe('TeamCalendarPage', () => {
  it('flags the days under the minimum staffing', async () => {
    const cal: TeamCalendar = {
      from: '2026-12-21',
      to: '2026-12-27',
      members: [{ employmentId: EMP, employeeNo: 'NV0001', fullName: 'Nguyễn Văn An', orgUnitId: OU }],
      absences: [
        { employmentId: EMP, kind: 'LEAVE', typeCode: 'ANNUAL', status: 'PENDING', startDate: '2026-12-22', endDate: '2026-12-22', startPart: 'FULL', endPart: 'FULL', unit: 'DAY' },
      ],
      staffing: [
        { date: '2026-12-21', orgUnitId: OU, scheduled: 2, awayApproved: 1, awayPending: 0, available: 1, minAvailable: 2, underMinimum: true, underMinimumIfPendingApproved: true },
        { date: '2026-12-22', orgUnitId: OU, scheduled: 2, awayApproved: 0, awayPending: 1, available: 2, minAvailable: 2, underMinimum: false, underMinimumIfPendingApproved: true },
      ],
    };
    server.use(...lookups, http.get(`${API}/attendance/team-calendar`, () => HttpResponse.json(cal)));
    await changeLanguage('en');
    renderPage(<TeamCalendarPage />);
    expect(await screen.findByText('Under minimum')).toBeInTheDocument();
    expect(screen.getAllByText('Under minimum if the pending requests are approved').length).toBeGreaterThan(0);
    expect(screen.getByText('ANNUAL')).toBeInTheDocument();
    expect(screen.getByText('Pending')).toBeInTheDocument();
  });
});

describe('MyTimesheetConfirmationPage', () => {
  const period: MyPeriod = {
    periodId: PERIOD,
    periodStart: '2026-11-01',
    periodEnd: '2026-11-30',
    periodStatus: 'IN_REVIEW',
    enabled: true,
    windowFrom: '2026-11-30',
    windowTo: '2026-12-05',
    open: true,
    answer: null,
    comment: null,
    correctionIds: [],
    answeredAt: null,
  };

  it('confirms my timesheet', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/attendance/me/timesheet-confirmations`, () => HttpResponse.json([period])),
      http.post(`${API}/attendance/me/timesheet-confirmations/${PERIOD}`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...period, answer: 'CONFIRMED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyTimesheetConfirmationPage />);
    expect(await screen.findByText('Not answered')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ action: 'CONFIRM' }));
  });

  it('disputes with a comment and shows a closed window', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/attendance/me/timesheet-confirmations`, () => HttpResponse.json([period])),
      http.post(`${API}/attendance/me/timesheet-confirmations/${PERIOD}`, async ({ request }) => {
        body = await request.json();
        return problem(409, 'confirmation-window-closed');
      }),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<MyTimesheetConfirmationPage />);
    await user.click(await screen.findByRole('button', { name: 'Báo sai sót' }));
    await user.type(await screen.findByRole('textbox'), 'Thiếu ngày 12/11');
    await user.click(screen.getByRole('button', { name: /OK/i }));
    await waitFor(() => expect(body).toEqual({ action: 'DISPUTE', comment: 'Thiếu ngày 12/11' }));
    expect(await screen.findByText('Hiện không thể xác nhận bảng công này.')).toBeInTheDocument();
  });
});

describe('SignoffPage', () => {
  it('signs off a unit', async () => {
    let body: unknown;
    const view: SignoffView = {
      periodId: PERIOD,
      periodStatus: 'IN_REVIEW',
      required: true,
      units: [{ orgUnitId: OU, employees: 12, openExceptions: 2, openRequests: 1, disputed: 1, signoff: null }],
    };
    server.use(
      ...lookups,
      http.get(`${API}/attendance/attendance-periods/${PERIOD}/signoffs`, () => HttpResponse.json(view)),
      http.post(`${API}/attendance/attendance-periods/${PERIOD}/signoffs`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ id: 's1', periodId: PERIOD, orgUnitId: OU, status: 'SIGNED', employeeCount: 12, openExceptions: 2, openRequests: 1, disputedCount: 1 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<SignoffPage periodId={PERIOD} />);
    expect(await screen.findByText('Sign-off is required before the close')).toBeInTheDocument();
    expect(await screen.findByText('KD – Sales')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Sign off' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ orgUnitId: OU, comment: null }));
  });
});

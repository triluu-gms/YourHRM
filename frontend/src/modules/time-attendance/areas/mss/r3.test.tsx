import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { Dashboard, MyPeriod } from './api';
import { MssDashboardPage } from './MssDashboardPage';
import { MyTimesheetConfirmationPage } from './MyTimesheetConfirmationPage';

// Dev4 ta-p2-r3: D-ta-r2-dev4-08 (late return after the gap of a SPLIT shift on the dashboard), D-ta-r2-dev4-02 (the
// employee sees why HR closed their comment-only dispute)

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
  counts: { PRESENT: 0, LATE: 2, ABSENT: 0, NOT_YET: 0, ON_LEAVE: 0, ON_TRIP: 0, WFH: 0, OFF: 0 },
  members: [
    {
      employmentId: EMP,
      employeeNo: 'NV0001',
      fullName: 'Nguyễn Văn An',
      orgUnitId: OU,
      status: 'LATE',
      firstIn: '06:58:00',
      shiftStart: '07:00:00',
      lateReturnBlockStart: '17:00:00',
      lateReturnAt: '17:25:00',
    },
    {
      employmentId: EMP2,
      employeeNo: 'NV0002',
      fullName: 'Trần Thị Bình',
      orgUnitId: OU,
      status: 'LATE',
      firstIn: '07:00:00',
      shiftStart: '07:00:00',
      lateReturnBlockStart: '17:00:00',
      lateReturnAt: null,
    },
  ],
  pendingCounts: { LEAVE: 0, OVERTIME: 0, CORRECTION: 0, TRIP: 0, WFH: 0 },
  pending: [],
  otWarnings: 0,
  otExceeded: 0,
};

describe('MssDashboardPage (round 3)', () => {
  it('shows a late return after the split-shift gap and who is not back yet (VI)', async () => {
    server.use(...lookups, http.get(`${API}/attendance/mss/dashboard`, () => HttpResponse.json(dashboard)));
    await changeLanguage('vi');
    renderPage(<MssDashboardPage />);
    expect(await screen.findByText('Về muộn sau giờ nghỉ giữa ca (17:25, ca từ 17:00)')).toBeInTheDocument();
    expect(screen.getByText('Chưa quay lại sau giờ nghỉ giữa ca (ca từ 17:00)')).toBeInTheDocument();
  });

  it('is translated to English', async () => {
    server.use(...lookups, http.get(`${API}/attendance/mss/dashboard`, () => HttpResponse.json(dashboard)));
    await changeLanguage('en');
    renderPage(<MssDashboardPage />);
    expect(await screen.findByText('Late back from the split-shift gap (17:25, block from 17:00)')).toBeInTheDocument();
  });
});

describe('MyTimesheetConfirmationPage (round 3)', () => {
  it('shows why HR closed the dispute (EN)', async () => {
    const period: MyPeriod = {
      periodId: PERIOD,
      periodStart: '2026-11-01',
      periodEnd: '2026-11-30',
      periodStatus: 'IN_REVIEW',
      enabled: true,
      windowFrom: '2026-11-30',
      windowTo: null,
      open: true,
      answer: 'DISPUTED',
      comment: 'Thiếu một ngày công',
      correctionIds: [],
      answeredAt: '2026-12-01T03:00:00Z',
      disputeClosedAt: '2026-12-02T03:00:00Z',
      disputeCloseReason: 'Checked against the terminal log',
    };
    server.use(http.get(`${API}/attendance/me/timesheet-confirmations`, () => HttpResponse.json([period])));
    await changeLanguage('en');
    renderPage(<MyTimesheetConfirmationPage />);
    expect(await screen.findByText('HR closed the dispute: Checked against the terminal log')).toBeInTheDocument();
    expect(screen.getByText('Thiếu một ngày công')).toBeInTheDocument();
  });
});

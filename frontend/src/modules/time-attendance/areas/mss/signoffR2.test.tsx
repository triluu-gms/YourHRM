import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { MyPeriod, SignoffView } from './api';
import { MyTimesheetConfirmationPage } from './MyTimesheetConfirmationPage';
import { SignoffPage } from './SignoffPage';

// Dev4 ta-p2-r2: D-ta-dev4-08 (confirm again after a recalculation), D-ta-dev4-09 (open disputes block the sign-off,
// a recalculation revokes it)

const OU = '018f0000-0000-7000-8000-0000000000c1';
const OU2 = '018f0000-0000-7000-8000-0000000000c2';
const PERIOD = '018f0000-0000-7000-8000-0000000000d1';

const lookups = [
  http.get(`${API}/core/org-units`, () =>
    HttpResponse.json([
      { id: OU, code: 'KD', nameVi: 'Phòng Kinh doanh', nameEn: 'Sales', depth: 0 },
      { id: OU2, code: 'KT', nameVi: 'Phòng Kế toán', nameEn: 'Accounting', depth: 0 },
    ]),
  ),
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([])),
  http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [], total: 0, page: 0, size: 20 })),
];

const period: MyPeriod = {
  periodId: PERIOD,
  periodStart: '2026-11-01',
  periodEnd: '2026-11-30',
  periodStatus: 'IN_REVIEW',
  enabled: true,
  windowFrom: '2026-11-30',
  windowTo: '2026-12-05',
  open: true,
  answer: 'RECONFIRM_REQUIRED',
  comment: null,
  correctionIds: [],
  answeredAt: '2026-12-01T03:00:00Z',
};

describe('MyTimesheetConfirmationPage (round 2)', () => {
  it('asks to confirm again after a recalculation (VI)', async () => {
    server.use(http.get(`${API}/attendance/me/timesheet-confirmations`, () => HttpResponse.json([period])));
    await changeLanguage('vi');
    renderPage(<MyTimesheetConfirmationPage />);
    expect(await screen.findByText('Cần xác nhận lại')).toBeInTheDocument();
    expect(screen.getByText(/vừa được tính lại và số công\/số giờ đã thay đổi/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Xác nhận' })).toBeEnabled();
  });
});

describe('SignoffPage (round 2)', () => {
  it('blocks the sign-off of a unit with open disputes and marks an automatic revocation (EN)', async () => {
    const view: SignoffView = {
      periodId: PERIOD,
      periodStatus: 'IN_REVIEW',
      required: true,
      units: [
        { orgUnitId: OU, employees: 12, openExceptions: 0, openRequests: 1, disputed: 1, openDisputes: 1, signoff: null },
        {
          orgUnitId: OU2,
          employees: 5,
          openExceptions: 0,
          openRequests: 0,
          disputed: 0,
          openDisputes: 0,
          signoff: {
            id: 's2',
            periodId: PERIOD,
            orgUnitId: OU2,
            status: 'REVOKED',
            employeeCount: 5,
            openExceptions: 0,
            openRequests: 0,
            disputedCount: 0,
            revokedAt: '2026-12-02T03:00:00Z',
            revokeReason: 'recalculated',
            autoRevoked: true,
          },
        },
      ],
    };
    server.use(...lookups, http.get(`${API}/attendance/attendance-periods/${PERIOD}/signoffs`, () => HttpResponse.json(view)));
    await changeLanguage('en');
    renderPage(<SignoffPage periodId={PERIOD} />);
    expect(await screen.findByText('KD – Sales')).toBeInTheDocument();
    const buttons = screen.getAllByRole('button', { name: 'Sign off' });
    expect(buttons).toHaveLength(2);
    expect(buttons[0]).toBeDisabled();
    expect(buttons[1]).toBeEnabled();
    expect(screen.getByText('Revoked automatically: the timesheet was recalculated')).toBeInTheDocument();
    expect(screen.getByText('Disputes in progress')).toBeInTheDocument();
  });
});

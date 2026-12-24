import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { meFixture } from '@/test/fixtures';
import { AttendancePermissions as P } from '../../permissions';
import type { Confirmation } from './api';
import { PeriodConfirmationsPage } from './PeriodConfirmationsPage';

// Dev4 ta-p2-r4 (D-ta-r3-dev4-02): HR closes a comment-only timesheet dispute with a reason

const PERIOD = '018f0000-0000-7000-8000-0000000000d1';
const OU = '018f0000-0000-7000-8000-0000000000c1';
const LE = '018f0000-0000-7000-8000-0000000000a1';
const E1 = '018f0000-0000-7000-8000-0000000000e1';
const E2 = '018f0000-0000-7000-8000-0000000000e2';
const E3 = '018f0000-0000-7000-8000-0000000000e3';
const scope = [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' as const }];
const me = (...codes: string[]) => ({ ...meFixture, permissions: [...meFixture.permissions, ...codes.map((code) => ({ code, scopes: scope }))] });

const base = { periodId: PERIOD, legalEntityId: LE, orgUnitId: OU, answeredAt: '2026-12-01T03:00:00Z' };
const open: Confirmation = { ...base, id: 'c1', employmentId: E1, status: 'DISPUTED', comment: 'Thiếu một ngày công', correctionIds: [] };
const withCorrections: Confirmation = { ...base, id: 'c2', employmentId: E2, status: 'DISPUTED', comment: 'Quên chấm', correctionIds: ['r1', 'r2'] };
const closed: Confirmation = {
  ...base,
  id: 'c3',
  employmentId: E3,
  status: 'DISPUTED',
  comment: 'Sai giờ vào',
  correctionIds: [],
  disputeClosedAt: '2026-12-02T03:00:00Z',
  disputeCloseReason: 'Đã đối chiếu máy chấm công',
  disputeClosedBy: '018f0000-0000-7000-8000-0000000000f1',
  disputeClosedByName: 'Phạm Thu HR',
};

const lookups = [
  http.get(`${API}/core/org-units`, () => HttpResponse.json([{ id: OU, code: 'KD', nameVi: 'Phòng Kinh doanh', nameEn: 'Sales', depth: 0 }])),
  http.get(`${API}/people/employees`, () =>
    HttpResponse.json({
      items: [
        { employmentId: E1, employeeNo: 'NV001', fullName: 'Trần Hoa' },
        { employmentId: E2, employeeNo: 'NV002', fullName: 'Lê Minh' },
        { employmentId: E3, employeeNo: 'NV003', fullName: 'Ngô Lan' },
      ],
      total: 3,
      page: 0,
      size: 200,
    }),
  ),
];

describe('PeriodConfirmationsPage (Dev4 round 4)', () => {
  it('closes a comment-only dispute with a required reason and shows who closed one (VI)', async () => {
    let rows: Confirmation[] = [open, withCorrections, closed];
    let posted: unknown = null;
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.TIMESHEET_VIEW, P.TIMESHEET_DISPUTE_CLOSE))),
      http.get(`${API}/attendance/attendance-periods/${PERIOD}/confirmations`, () => HttpResponse.json(rows)),
      http.post(`${API}/attendance/timesheet-confirmations/c1/close-dispute`, async ({ request }) => {
        posted = await request.json();
        const done: Confirmation = {
          ...open,
          disputeClosedAt: '2026-12-03T03:00:00Z',
          disputeCloseReason: 'Đủ công',
          disputeClosedByName: 'Phạm Thu HR',
        };
        rows = [done, withCorrections, closed];
        return HttpResponse.json(done);
      }),
    );
    await changeLanguage('vi');
    renderPage(<PeriodConfirmationsPage periodId={PERIOD} />);
    expect(await screen.findByText('NV001 – Trần Hoa')).toBeInTheDocument();
    // only the open comment-only dispute has the button
    const buttons = screen.getAllByRole('button', { name: 'Đóng khiếu nại' });
    expect(buttons).toHaveLength(1);
    expect(screen.getByText(/^Đóng bởi Phạm Thu HR lúc/)).toBeInTheDocument();
    expect(screen.getByText('Lý do: Đã đối chiếu máy chấm công')).toBeInTheDocument();
    expect(screen.getByText('Xử lý qua 2 yêu cầu điều chỉnh')).toBeInTheDocument();

    const user = userEvent.setup();
    await user.click(buttons[0]!);
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('Đóng khiếu nại bảng công')).toBeInTheDocument();
    expect(within(dialog).getByText(/Nhân viên sẽ được thông báo/)).toBeInTheDocument();
    // the reason is required: nothing is sent without it
    await user.click(within(dialog).getByRole('button', { name: /OK/i }));
    await waitFor(() => expect(posted).toBeNull());
    await user.type(within(dialog).getByLabelText('Lý do đóng'), 'Đủ công');
    await user.click(within(dialog).getByRole('button', { name: /OK/i }));
    await waitFor(() => expect(posted).toEqual({ reason: 'Đủ công' }));
    expect(await screen.findByText('Lý do: Đủ công')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Đóng khiếu nại' })).not.toBeInTheDocument());
  });

  it('hides the button without att.timesheet_dispute.close but still shows the closure (EN)', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () =>
        HttpResponse.json({ ...meFixture, permissions: meFixture.permissions.filter((p) => p.code !== P.TIMESHEET_DISPUTE_CLOSE) }),
      ),
      http.get(`${API}/attendance/attendance-periods/${PERIOD}/confirmations`, () => HttpResponse.json([open, closed])),
    );
    await changeLanguage('en');
    renderPage(<PeriodConfirmationsPage periodId={PERIOD} />);
    expect(await screen.findByText('NV001 – Trần Hoa')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Close dispute' })).not.toBeInTheDocument();
    expect(screen.getByText(/^Closed by Phạm Thu HR at/)).toBeInTheDocument();
    expect(screen.getByText('Reason: Đã đối chiếu máy chấm công')).toBeInTheDocument();
    expect(screen.getAllByText('Disputed').length).toBeGreaterThan(0);
  });
});

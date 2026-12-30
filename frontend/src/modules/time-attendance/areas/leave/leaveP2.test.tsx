import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { LeaveRequestRow, LeaveTypeRow } from './api';
import type { Cancellation, SiSickUsage } from './LeaveCancellation';
import { LeaveRequestDetailPage } from './LeaveRequestDetailPage';

// Dev4 ta-p2: BR-ATT-066 (cancel / shorten an approved leave) and BR-ATT-064 (SI sick days)

const EMP = '018f0000-0000-7000-8000-0000000000e1';
const T_SICK = '018f0000-0000-7000-8000-0000000000a2';
const REQ = '018f0000-0000-7000-8000-0000000000b1';
const A = `${API}/attendance`;

const sick: LeaveTypeRow = {
  id: T_SICK,
  version: 0,
  data: {
    code: 'SICK',
    nameVi: 'Nghỉ ốm',
    nameEn: 'Sick leave',
    category: 'SICK',
    paidBy: 'SI_FUND',
    minUnit: 'DAY',
    countingBasis: 'WORKING_DAY',
    tracksBalance: false,
    requiresSiClaimData: false,
    requiresAttachment: false,
    countsAsService: true,
    attendanceCode: 'Ô',
    payrollCategory: 'SI_LEAVE_DAYS',
    eligibility: {},
    statutory: true,
    status: 'ACTIVE',
    essRequestable: true,
  },
};

const request: LeaveRequestRow = {
  id: REQ,
  employmentId: EMP,
  personId: EMP,
  legalEntityId: null,
  orgUnitId: null,
  leaveTypeId: T_SICK,
  leaveTypeCode: 'SICK',
  requestUnit: 'DAY',
  startDate: '2026-12-01',
  endDate: '2026-12-03',
  startPart: 'FULL',
  endPart: 'FULL',
  durationDays: 3,
  reason: 'Cảm cúm',
  status: 'APPROVED',
  hasSiClaimData: false,
  createdAt: '2026-11-27T02:00:00Z',
};

const usage: SiSickUsage = {
  employmentId: EMP,
  year: 2026,
  usedDays: 28,
  pendingDays: 0,
  entitlementDays: 30,
  siYears: 6.5,
  hazardous: false,
  remainingDays: 2,
  status: 'NEAR',
  requests: [],
};

const history: Cancellation[] = [
  {
    id: 'c1',
    leaveRequestId: REQ,
    action: 'SHORTEN',
    actorRole: 'HR',
    reason: 'Đi làm lại sớm',
    oldEndDate: '2026-12-04',
    oldEndPart: 'FULL',
    newEndDate: '2026-12-03',
    newEndPart: 'FULL',
    oldDurationDays: 4,
    newDurationDays: 3,
    refundedDays: 1,
    retro: true,
    createdAt: '2026-12-05T02:00:00Z',
  },
];

const handlers = () => [
  http.get(`${A}/leave-types`, () => HttpResponse.json([sick])),
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([])),
  http.get(`${API}/core/org-units`, () => HttpResponse.json([])),
  http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [], total: 0, page: 0, size: 20 })),
  http.get(`${A}/leave-requests/${REQ}`, () => HttpResponse.json(request)),
  http.get(`${A}/employments/${EMP}/si-sick-usage`, () => HttpResponse.json(usage)),
  http.get(`${A}/leave-requests/${REQ}/cancellations`, () => HttpResponse.json(history)),
];

beforeEach(async () => {
  await changeLanguage('en');
});

describe('LeaveRequestDetailPage (phase 2)', () => {
  it('shows the SI sick days and the cancel history, and cancels an approved leave with a reason', async () => {
    let body: unknown;
    server.use(
      ...handlers(),
      http.post(`${A}/leave-requests/${REQ}/cancel`, async ({ request: r }) => {
        body = await r.json();
        return HttpResponse.json({ request: { ...request, status: 'CANCELLED' }, action: 'CANCEL', refundedDays: 0, retro: false });
      }),
    );
    const user = userEvent.setup();
    renderPage(<LeaveRequestDetailPage requestId={REQ} />);
    expect(await screen.findByText('SI sick days in 2026')).toBeInTheDocument();
    expect(screen.getByText('Near the entitlement')).toBeInTheDocument();
    expect(screen.getByText('Remaining: 2 days')).toBeInTheDocument();
    expect(await screen.findByText('Cancel / shorten history')).toBeInTheDocument();
    expect(screen.getByText('Đi làm lại sớm')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Cancel / shorten' }));
    const confirm = await screen.findByRole('button', { name: 'Confirm' });
    expect(confirm).toBeDisabled(); // a reason is required
    await user.type(screen.getByLabelText('Reason'), 'Khỏi bệnh');
    await user.click(screen.getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Khỏi bệnh' }));
  });

  it('renders the Vietnamese labels', async () => {
    server.use(...handlers());
    await changeLanguage('vi');
    renderPage(<LeaveRequestDetailPage requestId={REQ} />);
    expect(await screen.findByText('Ngày nghỉ ốm BHXH năm 2026')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Hủy / rút ngắn' })).toBeInTheDocument();
  });
});

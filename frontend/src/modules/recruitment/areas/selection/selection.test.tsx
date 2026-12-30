import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { meFixture } from '@/test/fixtures';
import { RecruitmentPermissions as P } from '../../permissions';
import type { InterviewView, OfferAnalytics, OfferView, ScorecardList } from './api';
import { MyInterviewPage } from './MyInterviewsPage';
import { OfferDetailPage } from './OfferPages';
import { SelectionReportsPage } from './SelectionReportsPage';

const I1 = '018f0000-0000-7000-8000-0000000000c1';
const O1 = '018f0000-0000-7000-8000-0000000000d1';
const APP = '018f0000-0000-7000-8000-0000000000a9';

/** The signed-in user with only the given recruitment permissions (tenant-wide). */
function meWithRec(...codes: string[]) {
  const me = {
    ...meFixture,
    permissions: codes.map((code) => ({
      code,
      scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }],
    })),
  };
  server.use(http.get(`${API}/core/me`, () => HttpResponse.json(me)));
}

const interview: InterviewView = {
  id: I1,
  applicationId: APP,
  candidateId: 'c1',
  candidateName: 'Trần Thị Ứng Viên',
  openingTitle: 'Kỹ sư phần mềm',
  roundNo: 1,
  interviewType: 'ONSITE',
  scheduledStartAt: '2026-12-01T03:00:00Z',
  scheduledEndAt: '2026-12-01T04:00:00Z',
  tzName: 'Asia/Ho_Chi_Minh',
  locationText: 'Phòng 1',
  meetingUrl: null,
  scorecardTemplateCode: null,
  scorecardDueAt: '2026-12-02T04:00:00Z',
  rescheduledFromId: null,
  status: 'SCHEDULED',
  cancelReasonCode: null,
  completedAt: null,
  proposedSlots: [],
  panel: [
    {
      id: 'p1',
      userAccountId: meFixture.user.id,
      employmentId: 'e1',
      displayName: 'Tôi',
      panelRole: 'INTERVIEWER',
      responseStatus: 'ACCEPTED',
      scorecardStatus: null,
    },
    { id: 'p2', userAccountId: 'u2', employmentId: 'e2', displayName: 'Bình', panelRole: 'LEAD', responseStatus: 'ACCEPTED', scorecardStatus: 'SUBMITTED' },
  ],
};

const blindList: ScorecardList = { scorecards: [], hiddenCount: 1, pending: ['Tôi'], blind: true };

const offer: OfferView = {
  id: O1,
  applicationId: APP,
  offerVersion: 1,
  previousOfferId: null,
  status: 'DRAFT',
  legalEntityId: 'le',
  orgUnitId: 'ou',
  gradeId: null,
  jobLevelCode: 'COLLEGE_OR_ABOVE',
  workLocationId: null,
  employmentType: 'FULL_TIME',
  fte: 1,
  startDate: '2027-01-15',
  contractTypeCode: 'INDEFINITE',
  contractTermMonths: null,
  probationDays: 90,
  probationPct: 80,
  salaryBasis: 'GROSS',
  amountsVisible: false,
  baseSalaryAmount: null,
  agreedNetAmount: null,
  currencyCode: 'VND',
  allowances: [],
  benefits: [],
  compaRatio: null,
  outOfBand: false,
  outOfBandJustification: null,
  grossEstimate: null,
  netEstimate: null,
  employeeInsuranceEstimate: null,
  pitEstimate: null,
  employerCostEstimate: null,
  simLegalPackId: null,
  simOverrideVersion: null,
  simEffectiveDate: null,
  simEngineVersion: null,
  simulatedAt: null,
  workPermitRequired: false,
  minorAtStart: false,
  expiresOn: null,
  workflowInstanceId: null,
  approvedBy: null,
  approvedAt: null,
  offerLetterDocumentId: null,
  sentAt: null,
  respondedAt: null,
  declineReasonCode: null,
  responseComment: null,
  findings: [],
};

describe('selection area', () => {
  it('submits my scorecard and keeps the others blind until then', async () => {
    meWithRec(P.SCORECARD_SUBMIT);
    let submitted: unknown = null;
    server.use(
      http.get(`${API}/recruitment/my/interviews/${I1}`, () => HttpResponse.json(interview)),
      http.get(`${API}/recruitment/my/interviews/${I1}/scorecards`, () => HttpResponse.json(blindList)),
      http.post(`${API}/recruitment/my/interviews/${I1}/scorecard/submit`, async ({ request }) => {
        submitted = await request.json();
        return HttpResponse.json({ id: 's1', status: 'SUBMITTED' });
      }),
    );
    renderPage(<MyInterviewPage interviewId={I1} />);
    expect(await screen.findByText(/Trần Thị Ứng Viên/)).toBeInTheDocument();
    expect(screen.getByText(/1 phiếu đang ẩn/)).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('Tiêu chí'), 'Java');
    await userEvent.type(screen.getByLabelText('Điểm (1–5)'), '4');
    await userEvent.click(screen.getByRole('button', { name: 'Nộp phiếu' }));
    await userEvent.click(await screen.findByRole('button', { name: /OK|Đồng ý|Có/ }));
    await waitFor(() => expect(submitted).not.toBeNull());
    expect(submitted).toMatchObject({ ratings: [{ criterion: 'Java', rating: 4 }] });
  });

  it('hides offer amounts without the compensation permission and lists the blocking findings of submit', async () => {
    meWithRec(P.OFFER_VIEW, P.OFFER_MANAGE);
    server.use(
      http.get(`${API}/recruitment/offers/${O1}`, () => HttpResponse.json(offer)),
      http.post(`${API}/recruitment/offers/${O1}/submit`, () =>
        problem(422, 'offer-checks-failed', 'The offer does not pass its checks', {
          findings: [{ code: 'probation-too-long', severity: 'BLOCK', message: 'Probation of 90 days exceeds 60' }],
        }),
      ),
    );
    renderPage(<OfferDetailPage offerId={O1} />);
    expect(await screen.findByText('Bạn không có quyền xem số tiền của offer')).toBeInTheDocument();
    expect(screen.getAllByText('Không có quyền xem').length).toBeGreaterThan(0);
    await userEvent.click(screen.getByRole('button', { name: 'Gửi duyệt' }));
    expect(await screen.findByTestId('finding-probation-too-long')).toHaveTextContent('Probation of 90 days exceeds 60');
  });

  it('shows that the candidate answered the offer through the portal (D-rec-dev3-02)', async () => {
    meWithRec(P.OFFER_VIEW);
    server.use(
      http.get(`${API}/recruitment/offers/${O1}`, () =>
        HttpResponse.json({ ...offer, status: 'ACCEPTED', respondedAt: '2026-12-20T03:00:00Z', responseChannel: 'PORTAL' }),
      ),
    );
    renderPage(<OfferDetailPage offerId={O1} />);
    expect(await screen.findByText('Ứng viên trả lời lúc')).toBeInTheDocument();
    expect(screen.getByText(/ứng viên trả lời qua cổng ứng viên/)).toBeInTheDocument();
  });

  it('says the estimate covers the base salary only (REC-P2C-01)', async () => {
    meWithRec(P.OFFER_VIEW);
    server.use(
      http.get(`${API}/recruitment/offers/${O1}`, () =>
        HttpResponse.json({
          ...offer,
          amountsVisible: true,
          baseSalaryAmount: 20000000,
          allowances: [{ componentCode: 'LUNCH', amount: 730000, frequency: 'MONTHLY' }],
          grossEstimate: 20000000,
          netEstimate: 17460000,
          simLegalPackId: 'pack',
          simOverrideVersion: 0,
          simEngineVersion: 'pay-1',
          simulatedAt: '2026-12-20T03:00:00Z',
          findings: [{ code: 'simulation-excludes-allowances', severity: 'WARN', message: 'base salary only' }],
        }),
      ),
    );
    renderPage(<OfferDetailPage offerId={O1} />);
    expect(await screen.findByText('Ước tính GROSS (chỉ lương cơ bản)')).toBeInTheDocument();
    expect(screen.getByText('Ước tính NET (chỉ lương cơ bản)')).toBeInTheDocument();
    expect(screen.getByText('Ước tính chưa gồm phụ cấp và thưởng')).toBeInTheDocument();
    expect(screen.getByTestId('finding-simulation-excludes-allowances')).toHaveTextContent('chưa gồm phụ cấp và thưởng');
  });

  it('records a decline with one of the five reasons, OTHER only with a comment (REC-P2C-05)', async () => {
    meWithRec(P.OFFER_VIEW, P.OFFER_RESPOND);
    let body: unknown = null;
    server.use(
      http.get(`${API}/recruitment/offers/${O1}`, () => HttpResponse.json({ ...offer, status: 'SENT' })),
      http.post(`${API}/recruitment/offers/${O1}/response`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...offer, status: 'DECLINED' });
      }),
    );
    const user = userEvent.setup();
    renderPage(<OfferDetailPage offerId={O1} />);
    await user.click(await screen.findByRole('button', { name: 'Ghi nhận phản hồi ứng viên' }));
    const pick = async (label: string, title: string) => {
      await user.click(screen.getByRole('combobox', { name: label }));
      const option = await waitFor(() => {
        const el = document.querySelector(`.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`);
        expect(el).not.toBeNull();
        return el as HTMLElement;
      });
      await user.click(option);
    };
    await pick('Phản hồi', 'Từ chối');
    await pick('Mã lý do', 'Khác');
    const ok = () => screen.getByRole('button', { name: /^(OK|Đồng ý)$/ });
    await user.click(ok());
    expect((await screen.findAllByText('Lý do "Khác" cần ghi chú (1–500 ký tự)')).length).toBeGreaterThan(0);
    expect(body).toBeNull();
    await user.type(screen.getByLabelText('Nhận xét'), 'Ứng viên đi du học');
    await user.click(ok());
    await waitFor(() => expect(body).toMatchObject({ response: 'DECLINE', declineReasonCode: 'OTHER', comment: 'Ứng viên đi du học' }));
  });

  it('shows when an accepted offer was reneged (D-rec-r2-dev3-01)', async () => {
    meWithRec(P.OFFER_VIEW);
    server.use(
      http.get(`${API}/recruitment/offers/${O1}`, () =>
        HttpResponse.json({
          ...offer,
          status: 'RENEGED',
          respondedAt: '2026-10-01T03:00:00Z',
          responseChannel: 'PORTAL',
          renegedAt: '2026-12-20T03:00:00Z',
        }),
      ),
    );
    renderPage(<OfferDetailPage offerId={O1} />);
    expect(await screen.findByText('Bội ước lúc')).toBeInTheDocument();
  });

  it('shows the offer analytics and interviewer activity', async () => {
    meWithRec(P.SELECTION_REPORT_VIEW);
    const analytics: OfferAnalytics = {
      from: '2026-09-01',
      to: '2026-11-30',
      sent: 4,
      byStatus: { ACCEPTED: 2, DECLINED: 1, EXPIRED: 1 },
      applicationsDecided: 4,
      applicationsAccepted: 2,
      applicationsReneged: 1,
      acceptanceRate: 0.5,
      renegedRate: 0.125,
      outcomesByApplication: { ACCEPTED: 1, RENEGED: 1, DECLINED: 1, EXPIRED: 1 },
      declineReasons: { SALARY: 1 },
      compaRatio: { '<0.8': 0, '1-1.1': 2 },
      outOfBand: 1,
      outOfBandShare: 0.25,
      gross: 3,
      net: 1,
      netShare: 0.25,
    };
    server.use(
      http.get(`${API}/recruitment/reports/offer-analytics`, () => HttpResponse.json(analytics)),
      http.get(`${API}/recruitment/reports/interviewer-activity`, () =>
        HttpResponse.json({
          from: '2026-09-01',
          to: '2026-11-30',
          interviews: 2,
          scorecardsExpected: 3,
          onTime: 1,
          slaCompliance: 0.3333,
          interviewers: [
            { userAccountId: 'u1', name: 'Nhân viên bob', interviews: 2, submitted: 1, onTime: 0, late: 1, missing: 1, slaCompliance: 0 },
          ],
        }),
      ),
    );
    renderPage(<SelectionReportsPage />);
    expect(await screen.findByText('Nhân viên bob')).toBeInTheDocument();
    expect(screen.getByText('SALARY')).toBeInTheDocument();
    expect(screen.getAllByText('50 %').length).toBeGreaterThan(0);
    expect(screen.getByText('33,3 %')).toBeInTheDocument();
    // D-rec-dev3-17: the rate is per application, with the reneged rate beside it
    expect(screen.getByText('Tỷ lệ nhận (theo hồ sơ)')).toBeInTheDocument();
    expect(screen.getByText('2/4 hồ sơ')).toBeInTheDocument();
    expect(screen.getByText('Tỷ lệ bội ước')).toBeInTheDocument();
    expect(screen.getByText('12,5 %')).toBeInTheDocument();
    expect(screen.getByText('Kết quả theo hồ sơ')).toBeInTheDocument();
  });
});

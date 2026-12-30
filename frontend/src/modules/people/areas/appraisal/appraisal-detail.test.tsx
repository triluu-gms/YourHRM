import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { meFixture } from '@/test/fixtures';
import { PeoplePermissions as P } from '../../permissions';
import { toGoalItems, type AppraisalDetail, type PeerReviewContext, type AppraisalView, type CycleView, type GoalView, type TemplateView } from './api';
import { KpiLibraryPage } from './KpiLibraryPage';
import { AppraisalTemplatesPage } from './AppraisalTemplatesPage';
import { AppraisalCycleDetailPage } from './AppraisalCycleDetailPage';
import { TeamAppraisalsPage } from './TeamAppraisalsPage';
import { AppraisalDetailPage, MyAppraisalDetailPage } from './AppraisalDetailPage';
import { MyPeerReviewPage } from './PeerReviewPages';

const CYCLE = '018f0000-0000-7000-8000-0000000000c1';
const TEMPLATE = '018f0000-0000-7000-8000-0000000000c2';
const APPRAISAL = '018f0000-0000-7000-8000-0000000000c3';
const GOAL = '018f0000-0000-7000-8000-0000000000c4';
const scope = [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' as const }];
const me = (...codes: string[]) => ({ ...meFixture, permissions: codes.map((code) => ({ code, scopes: scope })) });

const template: TemplateView = {
  id: TEMPLATE,
  code: 'STD',
  name: 'Standard',
  templateType: 'MIXED',
  goalWeight: 70,
  competencyWeight: 30,
  scoreMax: 5,
  competencies: [{ code: 'TEAM', name: 'Teamwork', weight: 100 }],
  ratingScale: [
    { code: 'A', name: 'Excellent', minScore: 4, guidePct: 20 },
    { code: 'B', name: 'Good', minScore: 0, guidePct: 80 },
  ],
  active: true,
  version: 0,
};

const cycle: CycleView = {
  id: CYCLE,
  code: 'AP2026',
  name: 'Annual 2026',
  cycleType: 'ANNUAL',
  periodStart: '2026-01-01',
  periodEnd: '2026-12-31',
  templateId: TEMPLATE,
  phase: 'CALIBRATION',
  appraisalCount: 1,
  version: 4,
};

const appraisal: AppraisalView = {
  id: APPRAISAL,
  employmentId: '018f0000-0000-7000-8000-0000000000c5',
  employeeNo: 'NV0001',
  employeeName: 'Nguyễn Văn An',
  appraisalType: 'ANNUAL',
  cycleId: CYCLE,
  cycleCode: 'AP2026',
  templateId: TEMPLATE,
  periodStart: '2026-01-01',
  periodEnd: '2026-12-31',
  status: 'CALIBRATION',
  goalsStatus: 'APPROVED',
  managerScore: 3.8,
  proposedRatingCode: 'B',
  version: 7,
};

const goal: GoalView = {
  id: GOAL,
  cycleId: CYCLE,
  appraisalId: APPRAISAL,
  goalLevel: 'INDIVIDUAL',
  goalKind: 'KPI',
  title: 'Revenue',
  unit: 'bn VND',
  targetValue: 10,
  weight: 100,
  sortOrder: 0,
  version: 0,
};

describe('appraisal p2c screens', () => {
  it('creates a KPI in the library', async () => {
    let body: unknown = null;
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.APPRAISAL_REVIEW, P.APPRAISAL_UPDATE))),
      http.get(`${API}/people/kpis`, () => HttpResponse.json([])),
      http.post(`${API}/people/kpis`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ id: 'k', ...(body as object), version: 0 }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<KpiLibraryPage />);
    await user.click(await screen.findByRole('button', { name: 'New KPI' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Code'), 'REV');
    await user.type(within(drawer).getByLabelText('KPI name'), 'Revenue');
    await user.type(within(drawer).getByLabelText('Unit'), 'bn VND');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toEqual({
        code: 'REV',
        name: 'Revenue',
        description: null,
        category: null,
        unit: 'bn VND',
        direction: 'HIGHER_BETTER',
        defaultWeight: null,
        active: true,
        version: null,
      }),
    );
  });

  it('creates an appraisal template with the default rating scale', async () => {
    let body: Record<string, unknown> | null = null;
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.APPRAISAL_VIEW, P.APPRAISAL_UPDATE))),
      http.get(`${API}/people/appraisal-templates`, () => HttpResponse.json([])),
      http.post(`${API}/people/appraisal-templates`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(template, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AppraisalTemplatesPage />);
    await user.click(await screen.findByRole('button', { name: 'New template' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Code'), 'STD');
    await user.type(within(drawer).getByLabelText('Name'), 'Standard');
    await user.click(within(drawer).getByRole('button', { name: 'Add competency' }));
    await user.type(within(drawer).getByLabelText('Competency code'), 'TEAM');
    await user.type(within(drawer).getByLabelText('Competency name'), 'Teamwork');
    await user.type(within(drawer).getAllByLabelText('Weight')[0]!, '100');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).not.toBeNull());
    expect(body).toMatchObject({
      code: 'STD',
      name: 'Standard',
      templateType: 'MIXED',
      goalWeight: 70,
      competencyWeight: 30,
      scoreMax: 5,
      competencies: [{ code: 'TEAM', name: 'Teamwork', weight: 100 }],
      active: true,
      version: null,
    });
    expect((body!.ratingScale as { code: string; minScore: number }[]).map((b) => [b.code, b.minScore])).toEqual([
      ['A', 4.5],
      ['B', 3.5],
      ['C', 2.5],
      ['D', 0],
    ]);
  });

  it('calibrates an appraisal of a cycle in calibration and requires a reason for a changed rating', async () => {
    let body: unknown = null;
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.APPRAISAL_VIEW, P.APPRAISAL_CALIBRATE))),
      http.get(`${API}/people/appraisal-cycles/${CYCLE}`, () => HttpResponse.json(cycle)),
      http.get(`${API}/people/appraisal-templates`, () => HttpResponse.json([template])),
      http.get(`${API}/people/appraisal-cycles/${CYCLE}/appraisals`, () => HttpResponse.json([appraisal])),
      http.get(`${API}/people/appraisal-cycles/${CYCLE}/calibration-sessions`, () => HttpResponse.json([])),
      http.get(`${API}/people/appraisal-cycles/${CYCLE}/distribution`, () =>
        HttpResponse.json({ cycleId: CYCLE, total: 1, counts: { A: 0, B: 1 }, deviations: [] }),
      ),
      http.post(`${API}/people/appraisal-cycles/appraisals/${APPRAISAL}/calibrate`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...appraisal, ratingCode: 'A' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AppraisalCycleDetailPage cycleId={CYCLE} />);
    expect(await screen.findByText('Nguyễn Văn An')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Calibrate' }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('combobox', { name: 'Rating' }));
    await user.click(await screen.findByTitle('A – Excellent'));
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    expect(await within(drawer).findByText("Changing the manager's proposed rating needs a reason")).toBeInTheDocument();
    await user.type(within(drawer).getByLabelText('Calibration reason'), 'Top seller');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ ratingCode: 'A', score: null, sessionId: null, reason: 'Top seller', version: 7 }));
  });

  it('lists the team appraisals of a line manager', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.APPRAISAL_REVIEW))),
      http.get(`${API}/people/appraisals/team`, () => HttpResponse.json([{ ...appraisal, status: 'MANAGER_REVIEW' }])),
    );
    await changeLanguage('vi');
    renderPage(<TeamAppraisalsPage />);
    expect(await screen.findByRole('link', { name: 'Nguyễn Văn An' })).toBeInTheDocument();
    expect(screen.getByText('Quản lý đánh giá')).toBeInTheDocument();
  });

  it('submits the manager review with a score per goal and competency', async () => {
    let body: unknown = null;
    const detail: AppraisalDetail = {
      appraisal: { ...appraisal, status: 'MANAGER_REVIEW', managerScore: null, proposedRatingCode: null },
      cycle: { ...cycle, phase: 'MANAGER_REVIEW' },
      template,
      goals: [goal],
      checkins: [],
      reviews: [],
    };
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.APPRAISAL_REVIEW))),
      http.get(`${API}/people/appraisals/${APPRAISAL}`, () => HttpResponse.json(detail)),
      http.post(`${API}/people/appraisals/${APPRAISAL}/manager-review/submit`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({});
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AppraisalDetailPage appraisalId={APPRAISAL} />);
    expect(await screen.findByRole('spinbutton', { name: 'Revenue' })).toBeInTheDocument();
    await user.type(screen.getByRole('spinbutton', { name: 'Revenue' }), '4');
    await user.type(screen.getByRole('spinbutton', { name: 'Teamwork' }), '3.5');
    await user.click(screen.getByRole('button', { name: 'Submit review' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(body).toEqual({ goalScores: { [GOAL]: 4 }, competencyScores: { TEAM: 3.5 }, recommendation: null, comment: null, version: null }),
    );
  });

  it('lets the employee add a goal to their own appraisal', async () => {
    let body: unknown = null;
    const detail: AppraisalDetail = {
      appraisal: { ...appraisal, status: 'DRAFT', goalsStatus: 'DRAFT', managerScore: null, proposedRatingCode: null },
      cycle: { ...cycle, phase: 'GOAL_SETTING' },
      template,
      goals: [goal],
      checkins: [],
      reviews: [],
    };
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.ESS_VIEW, P.ESS_REQUEST))),
      http.get(`${API}/people/me/appraisals/${APPRAISAL}`, () => HttpResponse.json(detail)),
      http.put(`${API}/people/me/appraisals/${APPRAISAL}/goals`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json([goal]);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyAppraisalDetailPage appraisalId={APPRAISAL} />);
    await user.click(await screen.findByRole('button', { name: 'Edit goals' }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('button', { name: 'Add goal' }));
    const titles = within(drawer).getAllByLabelText('Goal');
    await user.type(titles[1]!, 'Customer NPS');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).not.toBeNull());
    expect(body).toEqual({
      version: 7,
      goals: [
        { ...toGoalItems([goal])[0] },
        { goalKind: 'KPI', title: 'Customer NPS', description: null, kpiId: null, unit: null, targetValue: null, weight: null, parentGoalId: null, parentIndex: null, sortOrder: 1, id: null },
      ],
    });
  });

  it('offers the employee the active KPIs and the cycle goals to cascade from (PPL-P2C-05)', async () => {
    const detail: AppraisalDetail = {
      appraisal: { ...appraisal, status: 'DRAFT', goalsStatus: 'DRAFT', managerScore: null, proposedRatingCode: null },
      cycle: { ...cycle, phase: 'GOAL_SETTING' },
      template,
      goals: [goal],
      checkins: [],
      reviews: [],
    };
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.ESS_VIEW, P.ESS_REQUEST))),
      http.get(`${API}/people/me/appraisals/${APPRAISAL}`, () => HttpResponse.json(detail)),
      http.get(`${API}/people/me/kpis`, () => HttpResponse.json([{ id: 'k1', code: 'NPS', name: 'Net promoter score' }])),
      http.get(`${API}/people/me/appraisals/${APPRAISAL}/cycle-goals`, () =>
        HttpResponse.json([{ ...goal, id: 'g-company', appraisalId: null, goalLevel: 'COMPANY', title: 'Grow 20%' }]),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyAppraisalDetailPage appraisalId={APPRAISAL} />);
    await user.click(await screen.findByRole('button', { name: 'Edit goals' }));
    const drawer = await screen.findByRole('dialog');
    await user.click((await within(drawer).findAllByLabelText('KPI'))[0]!);
    expect(await screen.findByText('NPS – Net promoter score')).toBeInTheDocument();
    await user.click(within(drawer).getAllByLabelText('Parent goal')[0]!);
    expect(await screen.findByText('Grow 20%')).toBeInTheDocument();
  });

  it('reopens approved goals with a reason and lists replaced goals as history (PPL-P2C-08)', async () => {
    let body: unknown = null;
    const old: GoalView = { ...goal, id: 'g-old', title: 'Old revenue', status: 'SUPERSEDED', supersededAt: '2026-03-01T03:00:00Z', supersededReason: 'Market change' };
    const detail: AppraisalDetail = {
      appraisal: { ...appraisal, status: 'DRAFT', goalsStatus: 'APPROVED', managerScore: null, proposedRatingCode: null },
      cycle: { ...cycle, phase: 'MID_REVIEW' },
      template,
      goals: [goal, old],
      checkins: [],
      reviews: [],
    };
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.APPRAISAL_REVIEW))),
      http.get(`${API}/people/appraisals/${APPRAISAL}`, () => HttpResponse.json(detail)),
      http.post(`${API}/people/appraisals/${APPRAISAL}/goals/reopen`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...detail.appraisal, goalsStatus: 'RETURNED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AppraisalDetailPage appraisalId={APPRAISAL} />);
    expect(await screen.findByText('Replaced goals (history, not scored)')).toBeInTheDocument();
    expect(screen.getByText('Market change')).toBeInTheDocument();
    expect(toGoalItems([goal, old]).map((g) => g.id)).toEqual([GOAL]);
    await user.click(screen.getByRole('button', { name: 'Reopen goals' }));
    const dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByLabelText('Reason'), 'Targets changed mid-year');
    await user.click(within(dialog).getByRole('button', { name: 'Reopen goals' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Targets changed mid-year', version: 7 }));
  });

  it('lets a peer score the approved goals of the appraisal they were asked to review (PPL-P2C-06)', async () => {
    let body: unknown = null;
    const REVIEW = '018f0000-0000-7000-8000-0000000000c9';
    const ctx: PeerReviewContext = {
      reviewId: REVIEW,
      appraisalId: APPRAISAL,
      employeeNo: 'NV0001',
      employeeName: 'Nguyễn Văn An',
      jobTitle: 'Sales executive',
      orgUnit: 'Sales',
      cycleCode: 'AP2026',
      cycleName: 'Annual 2026',
      periodStart: '2026-01-01',
      periodEnd: '2026-12-31',
      appraisalStatus: 'SELF_REVIEW',
      template,
      goals: [{ id: GOAL, goalKind: 'KPI', title: 'Revenue', unit: 'bn VND', targetValue: 10, weight: 100 }],
      review: { id: REVIEW, appraisalId: APPRAISAL, reviewerType: 'PEER', goalScores: {}, competencyScores: {}, status: 'DRAFT', version: 0 },
    };
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.ESS_VIEW, P.ESS_REQUEST))),
      http.get(`${API}/people/me/peer-reviews/${REVIEW}`, () => HttpResponse.json(ctx)),
      http.post(`${API}/people/me/appraisals/${APPRAISAL}/peer-review/submit`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...ctx.review, status: 'SUBMITTED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyPeerReviewPage reviewId={REVIEW} />);
    expect(await screen.findByText('Sales executive')).toBeInTheDocument();
    expect(screen.getByText(/never shown to the employee/)).toBeInTheDocument();
    await user.type(screen.getByRole('spinbutton', { name: 'Revenue' }), '4');
    await user.type(screen.getByRole('spinbutton', { name: 'Teamwork' }), '5');
    await user.click(screen.getByRole('button', { name: 'Submit review' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(body).toEqual({ goalScores: { [GOAL]: 4 }, competencyScores: { TEAM: 5 }, recommendation: null, comment: null, version: 0 }),
    );
  });

  it('shows the manager the peer average for reference and withdraws an unsent peer request (PPL-P2C-06)', async () => {
    let removed = false;
    const PEER = '018f0000-0000-7000-8000-0000000000ca';
    const detail: AppraisalDetail = {
      appraisal: { ...appraisal, status: 'MANAGER_REVIEW', peerAverage: 4.25, peersSubmitted: 1, peersInvited: 2 },
      cycle: { ...cycle, phase: 'MANAGER_REVIEW', peerReviewEnabled: true },
      template,
      goals: [goal],
      checkins: [],
      reviews: [{ id: PEER, appraisalId: APPRAISAL, reviewerType: 'PEER', reviewerName: 'Lê Chi', goalScores: {}, competencyScores: {}, status: 'DRAFT', version: 0 }],
    };
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.APPRAISAL_REVIEW))),
      http.get(`${API}/people/appraisals/${APPRAISAL}`, () => HttpResponse.json(detail)),
      http.delete(`${API}/people/appraisals/${APPRAISAL}/peer-reviewers/${PEER}`, () => {
        removed = true;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AppraisalDetailPage appraisalId={APPRAISAL} />);
    expect(await screen.findByText('Average 4.25 – 1/2 submitted (reference only)')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Ask for peer reviews' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Withdraw request' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(removed).toBe(true));
  });
});

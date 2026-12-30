import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meFixture } from '@/test/fixtures';
import type { Me } from '@/shared/auth';
import { changeLanguage } from '@/shared/i18n';
import { filterMenu } from '@/shared/navigation';
import { RecruitmentPermissions as P } from '../../permissions';
import type { ApplicationView, CandidateView, Funnel, StageView } from './api';
import { candidatesMenu } from './menu';
import { CandidatesPage } from './CandidatesPage';
import { CandidateDetailPage } from './CandidateDetailPage';
import { PipelineBoardPage } from './PipelineBoardPage';
import { MessageTemplatesPage } from './MessageTemplatesPage';
import { PipelineReportsPage } from './PipelineReportsPage';

const C1 = '018f0000-0000-7000-8000-0000000000c1';
const C2 = '018f0000-0000-7000-8000-0000000000c2';
const O1 = '018f0000-0000-7000-8000-0000000000d1';
const A1 = '018f0000-0000-7000-8000-0000000000a1';
const S_NEW = '018f0000-0000-7000-8000-0000000000f1';
const S_SCR = '018f0000-0000-7000-8000-0000000000f2';
const S_REJ = '018f0000-0000-7000-8000-0000000000f3';

/** The fixture user with only the given recruitment codes (the shared fixture has none). */
function meRec(...codes: string[]): Me {
  return {
    ...meFixture,
    permissions: codes.map((code) => ({ code, scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }] })),
  };
}
const ALL = Object.values(P);

const candidate: CandidateView = {
  id: C1,
  fullName: 'Nguyễn Thị Lan',
  birthDate: '1995-04-02',
  emailMasked: 'l***@example.com',
  phoneMasked: '+84*******89',
  hasAddress: false,
  skills: ['Java', 'SQL'],
  tags: [],
  compensationMasked: true,
  rehireIneligible: false,
  sourceChannel: 'TOPCV',
  status: 'ACTIVE',
  createdAt: '2026-12-01T02:00:00Z',
  version: 1,
};

const stage = (id: string, code: string, nameVi: string, nameEn: string, seq: number): StageView => ({
  id, seq, code, nameVi, nameEn, stageType: code, active: true, version: 0,
});
const pipeline = [stage(S_NEW, 'NEW', 'Mới', 'New', 10), stage(S_SCR, 'SCREENING', 'Sàng lọc', 'Screening', 20), stage(S_REJ, 'REJECTED', 'Bị loại', 'Rejected', 90)];

const application: ApplicationView = {
  id: A1,
  candidateId: C1,
  candidateName: 'Nguyễn Thị Lan',
  openingId: O1,
  openingCode: 'OP-01',
  openingTitle: 'Java developer',
  sourceChannel: 'TOPCV',
  status: 'ACTIVE',
  stage: { id: S_NEW, code: 'NEW', nameVi: 'Mới', nameEn: 'New', stageType: 'NEW' },
  knockoutFlag: true,
  internal: false,
  appliedAt: '2026-12-02T02:00:00Z',
  version: 3,
};

describe('candidates menu', () => {
  it('shows only the entries the user may open', async () => {
    await changeLanguage('en');
    const out = filterMenu(candidatesMenu, (...codes) => codes.includes(P.CANDIDATE_VIEW));
    expect(out[0]?.children?.map((c) => c.path)).toEqual(['/recruitment/candidates']);
  });
});

describe('CandidatesPage', () => {
  it('lists masked candidates and opens the existing one on a duplicate e-mail', async () => {
    let q: string | null = null;
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meRec(...ALL))),
      http.get(`${API}/recruitment/candidates`, ({ request }) => {
        q = new URL(request.url).searchParams.get('q');
        return HttpResponse.json({
          items: [{ id: C1, fullName: 'Nguyễn Thị Lan', emailMasked: 'l***@example.com', phoneMasked: null, skills: ['Java'], tags: [], sourceChannel: 'TOPCV', status: 'ACTIVE', applicationCount: 2, lastAppliedAt: null }],
          hasMore: false,
        });
      }),
      http.post(`${API}/recruitment/candidates`, () => problem(409, 'duplicate-candidate', 'exists', { candidateId: C2 })),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CandidatesPage />);
    expect(await screen.findByRole('link', { name: 'Nguyễn Thị Lan' })).toBeInTheDocument();
    expect(screen.getByText('l***@example.com')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Name, e-mail, phone'), 'lan{Enter}');
    await waitFor(() => expect(q).toBe('lan'));

    await user.click(screen.getByRole('button', { name: /Add candidate/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Full name'), 'Lan');
    await user.type(within(drawer).getByLabelText('E-mail'), 'lan@example.com');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    expect(await within(drawer).findByText('This e-mail already belongs to a candidate.')).toBeInTheDocument();
    expect(within(drawer).getByRole('link', { name: 'Open the existing candidate' })).toHaveAttribute('href', `/recruitment/candidates/${C2}`);
  });

  it('hides the create action without rec.candidate.manage', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meRec(P.CANDIDATE_VIEW))),
      http.get(`${API}/recruitment/candidates`, () => HttpResponse.json({ items: [], hasMore: false })),
    );
    await changeLanguage('en');
    renderPage(<CandidatesPage />);
    expect(await screen.findByText('Candidates', { selector: 'h3' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Add candidate/ })).not.toBeInTheDocument();
  });
});

describe('CandidateDetailPage', () => {
  it('masks contacts and compensation, reveals the e-mail on demand and shows the timeline', async () => {
    let revealed = 0;
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meRec(...ALL))),
      http.get(`${API}/recruitment/candidates/${C1}`, () => HttpResponse.json(candidate)),
      http.get(`${API}/recruitment/applications`, () => HttpResponse.json({ items: [application], hasMore: false })),
      http.get(`${API}/recruitment/candidates/${C1}/contact`, () => {
        revealed++;
        return HttpResponse.json({ candidateId: C1, email: 'lan@example.com', phone: '+84901234589' });
      }),
      http.get(`${API}/recruitment/candidates/${C1}/timeline`, () =>
        HttpResponse.json([
          { kind: 'MESSAGE', at: '2026-12-03T02:00:00Z', refId: 'm1', detail: 'ACK_DEFAULT (EMAIL, vi-VN)', status: 'QUEUED' },
          { kind: 'STAGE', at: '2026-12-02T02:00:00Z', refId: 'h1', openingTitle: 'Java developer', detail: 'Mới' },
        ]),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CandidateDetailPage candidateId={C1} />);
    expect(await screen.findByText('l***@example.com')).toBeInTheDocument();
    expect(screen.getByText('Hidden')).toBeInTheDocument();
    await user.click(screen.getAllByRole('button', { name: 'eye' })[0] as HTMLElement);
    expect(await screen.findByText('lan@example.com')).toBeInTheDocument();
    expect(revealed).toBe(1);
    await user.click(screen.getByRole('tab', { name: 'Timeline' }));
    expect(await screen.findByText('ACK_DEFAULT (EMAIL, vi-VN)')).toBeInTheDocument();
    expect(screen.getByText('Queued')).toBeInTheDocument();
  });
});

describe('PipelineBoardPage', () => {
  it('shows applications per stage and moves one', async () => {
    let moved: unknown;
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meRec(...ALL))),
      http.get(`${API}/recruitment/openings/${O1}/pipeline`, () => HttpResponse.json(pipeline)),
      http.get(`${API}/recruitment/applications`, () => HttpResponse.json({ items: [application], hasMore: false })),
      http.post(`${API}/recruitment/applications/${A1}/move`, async ({ request }) => {
        moved = await request.json();
        return HttpResponse.json({ ...application, stage: { ...application.stage, id: S_SCR, stageType: 'SCREENING' } });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PipelineBoardPage openingId={O1} />);
    const card = await screen.findByTestId(`card-${A1}`);
    expect(within(card).getByText('Knock-out flagged')).toBeInTheDocument();
    expect(screen.getByText('Closed')).toBeInTheDocument();
    await user.click(within(card).getByRole('combobox', { name: 'Move to…' }));
    await user.click(await screen.findByTitle('Screening'));
    await waitFor(() => expect(moved).toEqual({ stageId: S_SCR, version: 3 }));
  });
});

describe('MessageTemplatesPage', () => {
  it('labels the automatic codes and suggests the slot-choice invitation (D-rec-r2-dev3-06)', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meRec(...ALL))),
      http.get(`${API}/recruitment/message-templates`, () =>
        HttpResponse.json([
          { code: 'INTERVIEW_SLOTS_PROPOSED', purpose: 'INVITATION', channel: 'EMAIL', subjectVi: 'Mời chọn giờ', bodyVi: '{{portalLink}}', active: true, builtIn: false, version: 1 },
          { code: 'INTERVIEW_SCHEDULED', purpose: 'INVITATION', channel: 'EMAIL', subjectVi: 'Xác nhận lịch', bodyVi: 'x', active: true, builtIn: false, version: 1 },
        ]),
      ),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<MessageTemplatesPage />);
    expect(await screen.findByText('Mời chọn giờ phỏng vấn (có link cổng ứng viên)')).toBeInTheDocument();
    expect(screen.getByText('Xác nhận lịch phỏng vấn')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Thêm mẫu thư/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Mã'), 'slots');
    expect(await screen.findByText(/^INTERVIEW_SLOTS_PROPOSED: /)).toBeInTheDocument();
  });

  it('shows the problem of an unknown placeholder', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meRec(...ALL))),
      http.get(`${API}/recruitment/message-templates`, () =>
        HttpResponse.json([{ code: 'ACK_DEFAULT', purpose: 'ACKNOWLEDGEMENT', channel: 'EMAIL', subjectVi: 'Đã nhận hồ sơ', bodyVi: 'x', active: true, builtIn: true, version: 0 }]),
      ),
      http.put(`${API}/recruitment/message-templates`, () => problem(422, 'unknown-placeholder', 'salary')),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MessageTemplatesPage />);
    expect(await screen.findByText('ACK_DEFAULT')).toBeInTheDocument();
    expect(screen.getByText('Built-in')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /New template/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Code'), 'INVITE_HR');
    await user.type(within(drawer).getByLabelText('Body (Vietnamese)'), 'Mời {{{{salary}}');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    expect(await within(drawer).findByText('The template uses an unsupported placeholder.')).toBeInTheDocument();
  });
});

describe('PipelineReportsPage', () => {
  it('renders the funnel, time to fill and rejection reasons', async () => {
    const funnel: Funnel = {
      applications: 4,
      stages: [
        { stageType: 'NEW', reached: 4, conversionPct: null },
        { stageType: 'SCREENING', reached: 3, conversionPct: 75 },
      ],
      bySource: [{ sourceChannel: 'TOPCV', applications: 2, hired: 1, hireRatePct: 50 }],
    };
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meRec(...ALL))),
      http.get(`${API}/recruitment/reports/funnel`, () => HttpResponse.json(funnel)),
      http.get(`${API}/recruitment/reports/time-to-fill`, () =>
        HttpResponse.json({ hires: 1, avgDaysToHire: 3, avgDaysToFill: 20, timeInStage: [{ stageType: 'NEW', transitions: 4, avgHours: 1.5 }] }),
      ),
      http.get(`${API}/recruitment/reports/rejection-reasons`, () =>
        HttpResponse.json([{ openingId: O1, openingCode: 'OP-01', fromStageType: 'SCREENING', reasonCode: 'SKILLS', count: 1 }]),
      ),
    );
    await changeLanguage('en');
    renderPage(<PipelineReportsPage />);
    expect(await screen.findByText('Funnel (4 applications)')).toBeInTheDocument();
    expect(await screen.findByText('20 days')).toBeInTheDocument();
    expect(await screen.findByText('SKILLS')).toBeInTheDocument();
    expect(screen.getByText('50%')).toBeInTheDocument();
  });
});

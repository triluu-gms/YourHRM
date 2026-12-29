import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meFixture } from '@/test/fixtures';
import type { Me } from '@/shared/auth';
import { changeLanguage, type UiLanguage } from '@/shared/i18n';
import { RecruitmentPermissions as P } from '../../permissions';
import type { ApplicationView, CandidateView, StageView } from './api';
import { AssignedApplicationsPage } from './AssignedApplicationsPage';
import { CandidateDetailPage } from './CandidateDetailPage';
import { PipelineBoardPage } from './PipelineBoardPage';

const C1 = '018f0000-0000-7000-8000-0000000000c1';
const O1 = '018f0000-0000-7000-8000-0000000000d1';
const A1 = '018f0000-0000-7000-8000-0000000000a1';
const F1 = '018f0000-0000-7000-8000-0000000000e1';
const S_NEW = '018f0000-0000-7000-8000-0000000000f1';

function meRec(...codes: string[]): Me {
  return {
    ...meFixture,
    permissions: codes.map((code) => ({ code, scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }] })),
  };
}

const candidate: CandidateView = {
  id: C1,
  fullName: 'Nguyễn Thị Lan',
  emailMasked: 'l***@example.com',
  phoneMasked: null,
  hasAddress: false,
  skills: ['SQL'],
  tags: [],
  compensationMasked: false,
  rehireIneligible: false,
  status: 'ACTIVE',
  createdAt: '2026-12-01T02:00:00Z',
  version: 4,
};

const application: ApplicationView = {
  id: A1,
  candidateId: C1,
  candidateName: 'Nguyễn Thị Lan',
  openingId: O1,
  openingCode: 'OP-01',
  openingTitle: 'Java developer',
  sourceChannel: 'TOPCV',
  status: 'ACTIVE',
  stage: { id: S_NEW, code: 'SCREENING', nameVi: 'Sàng lọc', nameEn: 'Screening', stageType: 'SCREENING' },
  knockoutFlag: false,
  internal: false,
  appliedAt: '2026-12-02T02:00:00Z',
  version: 2,
};

describe('AssignedApplicationsPage', () => {
  it('lists assigned applications without a candidate link and shows the stage history', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meRec(P.APPLICATION_VIEW_ASSIGNED))),
      http.get(`${API}/recruitment/assigned/applications`, () => HttpResponse.json({ items: [application], hasMore: false })),
      http.get(`${API}/recruitment/assigned/applications/${A1}/history`, () =>
        HttpResponse.json([
          {
            id: 'h2', fromStage: null, toStage: application.stage, fromStatus: 'ACTIVE', toStatus: 'ACTIVE',
            changedAt: '2026-12-04T02:00:00Z', bulk: false, secondsInStage: 2 * 86400 + 3 * 3600,
          },
        ]),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AssignedApplicationsPage />);
    const name = await screen.findByRole('button', { name: 'Nguyễn Thị Lan' });
    expect(screen.queryByRole('link', { name: 'Nguyễn Thị Lan' })).not.toBeInTheDocument();
    await user.click(name);
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('Time in previous stage: 2 d 3 h')).toBeInTheDocument();
  });
});

describe('CV parse review', () => {
  it('confirms the corrected fields and keeps empty ones', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meRec(P.CANDIDATE_VIEW, P.CANDIDATE_MANAGE))),
      http.get(`${API}/recruitment/candidates/${C1}`, () => HttpResponse.json(candidate)),
      http.get(`${API}/recruitment/applications`, () => HttpResponse.json({ items: [], hasMore: false })),
      http.get(`${API}/recruitment/candidates/${C1}/files`, () =>
        HttpResponse.json([{ id: F1, fileType: 'CV', documentId: 'd1', fileName: 'cv.txt', sensitive: false, parseStatus: 'PARSED', uploadedAt: '2026-12-02T02:00:00Z', version: 1 }]),
      ),
      http.get(`${API}/recruitment/candidates/${C1}/files/${F1}/parsed`, () =>
        HttpResponse.json({
          fileId: F1,
          parser: 'stub',
          parsed: { status: 'PARSED', fullName: 'Nguyen Thi Lan', email: 'lan@example.com', phone: null, birthDate: null, skills: ['Java'], languages: ['English'], confidence: { fullName: 0.6, email: 0.95 }, overallConfidence: 0.7 },
        }),
      ),
      http.post(`${API}/recruitment/candidates/${C1}/files/${F1}/confirm`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(candidate);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CandidateDetailPage candidateId={C1} />);
    await user.click(await screen.findByRole('tab', { name: 'Files' }));
    await user.click(await screen.findByRole('button', { name: 'Review parsing' }));
    const drawer = await screen.findByRole('dialog');
    const name = await within(drawer).findByLabelText(/Full name/);
    await waitFor(() => expect(name).toHaveValue('Nguyen Thi Lan'));
    expect(within(drawer).getByText('Confidence 95%')).toBeInTheDocument();
    await user.clear(name);
    await user.type(name, 'Nguyễn Thị Lan');
    await user.click(within(drawer).getByRole('button', { name: 'Confirm and update profile' }));
    await waitFor(() =>
      expect(body).toEqual({
        fields: { fullName: 'Nguyễn Thị Lan', email: 'lan@example.com', phone: null, birthDate: null, skills: ['SQL', 'Java'] },
        candidateVersion: 4,
      }),
    );
  });
});

describe('PipelineBoardPage add stage', () => {
  it('adds a stage to the opening and shows a refused type', async () => {
    let body: unknown;
    const pipeline: StageView[] = [{ id: S_NEW, seq: 10, code: 'NEW', nameVi: 'Mới', nameEn: 'New', stageType: 'NEW', active: true, version: 0 }];
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meRec(P.APPLICATION_VIEW, P.APPLICATION_MANAGE))),
      http.get(`${API}/recruitment/openings/${O1}/pipeline`, () => HttpResponse.json(pipeline)),
      http.get(`${API}/recruitment/applications`, () => HttpResponse.json({ items: [], hasMore: false })),
      http.post(`${API}/recruitment/openings/${O1}/stages`, async ({ request }) => {
        body = await request.json();
        return problem(422, 'stage-type-not-addable', 'x');
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PipelineBoardPage openingId={O1} />);
    await user.click(await screen.findByRole('button', { name: 'Add stage to opening' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Code'), 'TECH_TEST');
    await user.type(within(drawer).getByLabelText('Name (Vietnamese)'), 'Bài test kỹ thuật');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ code: 'TECH_TEST', nameVi: 'Bài test kỹ thuật', stageType: 'INTERVIEW', seq: null }));
    expect(await within(drawer).findByText('This stage type comes from the template and cannot be added.')).toBeInTheDocument();
  });
});

describe('Candidate files scan status (D-rec-r2-dev4-06)', () => {
  const files = [
    { id: F1, fileType: 'COVER_LETTER', documentId: 'd1', fileName: 'thu-xin-viec.pdf', mediaType: 'application/pdf', sizeBytes: 1200, scanStatus: 'PENDING', sensitive: false, parseStatus: 'NONE', uploadedAt: '2026-12-02T02:00:00Z', version: 1 },
    { id: 'f2', fileType: 'DEGREE', documentId: 'd2', fileName: 'bang-cap.pdf', mediaType: 'application/pdf', sizeBytes: 900, scanStatus: 'CLEAN', sensitive: false, parseStatus: 'NONE', uploadedAt: '2026-12-01T02:00:00Z', version: 1 },
  ];

  it.each<[UiLanguage, string, string, string, string]>([
    ['vi', 'Tệp đính kèm', 'Đang quét', 'An toàn', 'Tải về'],
    ['en', 'Files', 'Scanning', 'Clean', 'Download'],
  ])('shows a file being scanned with its name, %s, and no download until clean', async (lang, tab, scanning, clean, download) => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meRec(P.CANDIDATE_VIEW))),
      http.get(`${API}/recruitment/candidates/${C1}`, () => HttpResponse.json(candidate)),
      http.get(`${API}/recruitment/applications`, () => HttpResponse.json({ items: [], hasMore: false })),
      http.get(`${API}/recruitment/candidates/${C1}/files`, () => HttpResponse.json(files)),
    );
    await changeLanguage(lang);
    const user = userEvent.setup();
    renderPage(<CandidateDetailPage candidateId={C1} />);
    await user.click(await screen.findByRole('tab', { name: tab }));
    const pendingRow = (await screen.findByText('thu-xin-viec.pdf')).closest('tr')!;
    expect(within(pendingRow).getByText(scanning)).toBeInTheDocument();
    expect(within(pendingRow).getByRole('button', { name: download })).toBeDisabled();
    const cleanRow = screen.getByText('bang-cap.pdf').closest('tr')!;
    expect(within(cleanRow).getByText(clean)).toBeInTheDocument();
    expect(within(cleanRow).getByRole('button', { name: download })).toBeEnabled();
  });
});

describe('Candidate file upload size (D-rec-r3-dev4-03)', () => {
  const TOO_LARGE_VI = 'Tệp tải lên quá lớn: vượt giới hạn 20 MB. Hãy chọn tệp nhỏ hơn hoặc tải từng tệp.';

  function setup(onPost: () => Response) {
    let posts = 0;
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meRec(P.CANDIDATE_VIEW, P.CANDIDATE_MANAGE))),
      http.get(`${API}/recruitment/candidates/${C1}`, () => HttpResponse.json(candidate)),
      http.get(`${API}/recruitment/applications`, () => HttpResponse.json({ items: [], hasMore: false })),
      http.get(`${API}/recruitment/candidates/${C1}/files`, () => HttpResponse.json([])),
      http.post(`${API}/recruitment/candidates/${C1}/files`, () => {
        posts += 1;
        return onPost();
      }),
    );
    return { posts: () => posts };
  }

  async function chooseFile(file: File) {
    await changeLanguage('vi');
    const user = userEvent.setup();
    const { container } = renderPage(<CandidateDetailPage candidateId={C1} />);
    await user.click(await screen.findByRole('tab', { name: 'Tệp đính kèm' }));
    await screen.findByRole('button', { name: /Tải tệp lên/ });
    const input = container.querySelector('input[type="file"]') as HTMLInputElement;
    await user.upload(input, file);
  }

  it('refuses a file over 20MB before sending it, with the vi message', async () => {
    const api = setup(() => HttpResponse.json({}));
    const big = new File(['x'], 'cv-lon.pdf', { type: 'application/pdf' });
    Object.defineProperty(big, 'size', { value: 20 * 1024 * 1024 + 1 });
    await chooseFile(big);
    expect(await screen.findByText(TOO_LARGE_VI)).toBeInTheDocument();
    expect(api.posts()).toBe(0);
  });

  it('shows the vi message when the server answers 413 upload-too-large', async () => {
    const api = setup(() =>
      problem(413, 'upload-too-large', "The upload exceeds the server's size limit per file or per request", {
        maxUploadBytes: 20 * 1024 * 1024,
      }),
    );
    await chooseFile(new File(['%PDF-1.4'], 'cv.pdf', { type: 'application/pdf' }));
    expect(await screen.findByText(TOO_LARGE_VI)).toBeInTheDocument();
    expect(api.posts()).toBe(1);
  });
});

describe('PipelineBoardPage add application (D-rec-r5-dev1-03)', () => {
  const pipeline: StageView[] = [{ id: S_NEW, seq: 10, code: 'NEW', nameVi: 'Mới', nameEn: 'New', stageType: 'NEW', active: true, version: 0 }];
  const REUSED: Record<UiLanguage, string> = {
    en: "An existing candidate profile was used (the employee's or one with the same e-mail); the details you entered did not overwrite it.",
    vi: 'Đã dùng hồ sơ ứng viên có sẵn (của nhân viên hoặc trùng e-mail); thông tin vừa nhập không ghi đè hồ sơ.',
  };
  const LABELS: Record<UiLanguage, { open: string; name: string; save: string; created: string }> = {
    en: { open: 'Add application', name: 'Full name', save: 'Save', created: 'Created' },
    vi: { open: 'Thêm hồ sơ', name: 'Họ và tên', save: 'Lưu', created: 'Đã tạo' },
  };

  function setup(candidateReused: boolean, screeningQuestions: unknown[] = []) {
    const sent: { body?: unknown } = {};
    server.use(
      http.get(`${API}/recruitment/openings/${O1}`, () => HttpResponse.json({ id: O1, screeningQuestions })),
      http.get(`${API}/core/me`, () => HttpResponse.json(meRec(P.APPLICATION_VIEW, P.APPLICATION_MANAGE, P.CANDIDATE_VIEW))),
      http.get(`${API}/recruitment/openings/${O1}/pipeline`, () => HttpResponse.json(pipeline)),
      http.get(`${API}/recruitment/applications`, () => HttpResponse.json({ items: [], hasMore: false })),
      http.get(`${API}/recruitment/candidates`, () => HttpResponse.json({ items: [], hasMore: false })),
      http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [] })),
      http.post(`${API}/recruitment/applications`, async ({ request }) => {
        sent.body = await request.json();
        return HttpResponse.json(
          {
            candidateId: C1, candidateCreated: !candidateReused, candidateReused, applicationId: A1, stageId: S_NEW,
            knockoutFlag: false, knockoutCodes: [], possibleDuplicates: [],
          },
          { status: 201 },
        );
      }),
    );
    return sent;
  }

  async function addLan(lang: UiLanguage) {
    const l = LABELS[lang];
    await changeLanguage(lang);
    const user = userEvent.setup();
    renderPage(<PipelineBoardPage openingId={O1} />);
    await user.click(await screen.findByRole('button', { name: l.open }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText(l.name), 'Nguyễn Thị Lan');
    await user.type(within(drawer).getByLabelText('E-mail'), 'lan@example.com');
    await user.click(within(drawer).getByRole('button', { name: l.save }));
  }

  it.each<UiLanguage>(['en', 'vi'])('says that an existing profile was used when candidateReused is true, %s', async (lang) => {
    const sent = setup(true);
    await addLan(lang);
    expect(await screen.findByText(REUSED[lang])).toBeInTheDocument();
    expect(sent.body).toMatchObject({
      openingId: O1,
      sourceChannel: 'MANUAL',
      internalEmploymentId: null,
      candidate: { fullName: 'Nguyễn Thị Lan', email: 'lan@example.com', phone: null },
    });
  });

  it('asks the opening screening questions, requires the required one and sends the answers (r6-dev1-03)', async () => {
    const sent = setup(false, [
      { code: 'RELOCATE', type: 'YES_NO', textVi: 'Có thể chuyển nơi làm việc?', textEn: 'Can relocate?', knockoutAnswer: false, required: true },
      { code: 'YEARS', type: 'NUMBER', textVi: 'Số năm kinh nghiệm', textEn: 'Years of experience' },
    ]);
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PipelineBoardPage openingId={O1} />);
    await user.click(await screen.findByRole('button', { name: 'Add application' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Full name'), 'Nguyễn Thị Lan');
    expect(await within(drawer).findByText('Can relocate?')).toBeInTheDocument();
    expect(within(drawer).getByText('Flag answer: false')).toBeInTheDocument();
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(drawer.querySelector('.ant-form-item-explain-error')).not.toBeNull());
    expect(sent.body).toBeUndefined();
    await user.click(within(drawer).getByLabelText('No'));
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(sent.body).toBeDefined());
    expect(sent.body).toMatchObject({ openingId: O1, screeningAnswers: { RELOCATE: false } });
  });

  it('shows no such message when the profile was created', async () => {
    const sent = setup(false);
    await addLan('en');
    expect(await screen.findByText(LABELS.en.created)).toBeInTheDocument();
    expect(sent.body).toBeDefined();
    expect(screen.queryByText(REUSED.en)).not.toBeInTheDocument();
  });
});

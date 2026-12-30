import { afterEach, describe, expect, it, vi } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { ConsentNotice, JobDetail, PortalConsent, PortalSession } from './api';
import { CareerSitePage } from './CareerSitePage';
import { CareerJobPage } from './CareerJobPage';
import { CandidatePortalPage } from './CandidatePortalPage';

const JOB = '018f0000-0000-7000-8000-00000000f001';
const SITE = `${API}/recruitment/career-site`;
const PORTAL = `${API}/recruitment/portal`;

const detail: JobDetail = {
  job: {
    id: JOB,
    code: 'OP-1',
    titleVi: 'Lập trình viên Java',
    titleEn: 'Java developer',
    orgUnitName: 'Khối Công nghệ',
    locationName: 'Hà Nội',
    salaryText: '22.000.000 – 28.000.000 VND',
    vacancies: 2,
  },
  jdVi: 'Xây dựng hệ thống HRM',
  jdEn: 'Build the HRM system',
  screeningQuestions: [{ code: 'RELOCATE', type: 'YES_NO', textVi: 'Bạn có thể chuyển nơi làm việc?', textEn: 'Can you relocate?', required: true }],
  jsonLd: { '@context': 'https://schema.org', '@type': 'JobPosting', title: 'Lập trình viên Java' },
};

const notices: ConsentNotice[] = [
  { purpose: 'APPLICATION_PROCESSING', version: 3, titleVi: 'Thông báo', bodyVi: 'Nội dung xử lý hồ sơ', bodyEn: 'Processing text' },
  { purpose: 'TALENT_POOL', version: 1, titleVi: 'Nguồn ứng viên', bodyVi: 'Nội dung nguồn ứng viên' },
];

describe('CareerSitePage (BR-REC-014)', () => {
  it('lists the published jobs and searches', async () => {
    const seen: string[] = [];
    server.use(
      http.get(`${SITE}/jobs`, ({ request }) => {
        seen.push(new URL(request.url).searchParams.get('q') ?? '');
        return HttpResponse.json([detail.job]);
      }),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<CareerSitePage />, { path: '/careers' });
    expect(await screen.findByRole('link', { name: 'Lập trình viên Java' })).toBeInTheDocument();
    expect(screen.getByText('Hà Nội')).toBeInTheDocument();
    expect(screen.getByText('22.000.000 – 28.000.000 VND')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Tìm theo chức danh, mô tả'), 'ke toan{Enter}');
    await waitFor(() => expect(seen).toContain('ke toan'));
    // vi/en switch
    await user.click(screen.getByRole('button', { name: 'English' }));
    expect(await screen.findByRole('link', { name: 'Java developer' })).toBeInTheDocument();
  });
});

describe('CareerJobPage (BR-REC-020/028/059, NFR-REC-002/003)', () => {
  afterEach(() => {
    vi.unstubAllEnvs();
  });

  it('shows the job with its JSON-LD and applies with consent, talent-pool opt-in, answers and CV', async () => {
    vi.stubEnv('VITE_REC_CAPTCHA_PROVIDER', 'stub');
    let form: Record<string, unknown> | undefined;
    let cv: string | undefined;
    server.use(
      http.get(`${SITE}/jobs/${JOB}`, () => HttpResponse.json(detail)),
      http.get(`${SITE}/consent-notices`, () => HttpResponse.json(notices)),
      http.post(`${SITE}/jobs/${JOB}/apply`, async ({ request }) => {
        const body = await request.formData();
        form = JSON.parse(await (body.get('application') as File).text()) as Record<string, unknown>;
        cv = (body.get('cv') as File | null)?.name;
        return HttpResponse.json({ applicationId: '018f0000-0000-7000-8000-00000000f0a1', duplicate: false }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CareerJobPage jobId={JOB} />, { path: `/careers/jobs/${JOB}` });
    expect(await screen.findByRole('heading', { name: 'Java developer' })).toBeInTheDocument();
    expect(screen.getByText('Build the HRM system')).toBeInTheDocument();
    await waitFor(() => expect(document.head.querySelector('script[type="application/ld+json"]')?.textContent).toContain('JobPosting'));

    await user.type(await screen.findByLabelText('Full name'), 'Nguyễn Văn An');
    await user.type(screen.getByLabelText('E-mail'), 'an@example.vn');
    await user.click(screen.getByLabelText('Yes'));
    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    await user.upload(input, new File(['%PDF-1.4'], 'cv.pdf', { type: 'application/pdf' }));

    // no consent, no CAPTCHA: nothing is sent
    await user.click(screen.getByRole('button', { name: 'Submit application' }));
    expect(await screen.findByText('You need to accept the privacy notice to apply')).toBeInTheDocument();
    expect(form).toBeUndefined();

    await user.click(screen.getByLabelText(/accept the privacy notice on processing my application \(version 3\)/));
    const pool = screen.getByLabelText(/talent pool .*version 1/);
    expect(pool).not.toBeChecked();
    await user.click(pool);
    await user.click(screen.getByLabelText('I am not a robot'));
    await user.click(screen.getByRole('button', { name: 'Submit application' }));
    expect(await screen.findByText(/Your application was sent/)).toBeInTheDocument();
    expect(form).toMatchObject({
      fullName: 'Nguyễn Văn An',
      email: 'an@example.vn',
      phone: null,
      consent: true,
      consentNoticeVersion: '3',
      talentPoolConsent: true,
      talentPoolNoticeVersion: '1',
      screeningAnswers: [{ code: 'RELOCATE', answer: true }],
    });
    expect(String(form?.captchaToken)).toMatch(/^stub-/);
    expect(cv).toBe('cv.pdf');
  });

  it('shows no CAPTCHA and sends no token when no provider is configured (REC-P2C-03)', async () => {
    vi.stubEnv('VITE_REC_CAPTCHA_PROVIDER', '');
    let form: Record<string, unknown> | undefined;
    server.use(
      http.get(`${SITE}/jobs/${JOB}`, () => HttpResponse.json(detail)),
      http.get(`${SITE}/consent-notices`, () => HttpResponse.json(notices)),
      http.post(`${SITE}/jobs/${JOB}/apply`, async ({ request }) => {
        const body = await request.formData();
        form = JSON.parse(await (body.get('application') as File).text()) as Record<string, unknown>;
        return HttpResponse.json({ applicationId: '018f0000-0000-7000-8000-00000000f0a2', duplicate: false }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CareerJobPage jobId={JOB} />, { path: `/careers/jobs/${JOB}` });
    await user.type(await screen.findByLabelText('Full name'), 'Trần Thị Bình');
    await user.type(screen.getByLabelText('E-mail'), 'binh@example.vn');
    await user.click(screen.getByLabelText('Yes'));
    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    await user.upload(input, new File(['%PDF-1.4'], 'cv.pdf', { type: 'application/pdf' }));
    expect(screen.queryByLabelText('I am not a robot')).not.toBeInTheDocument();
    await user.click(screen.getByLabelText(/accept the privacy notice on processing my application \(version 3\)/));
    await user.click(screen.getByRole('button', { name: 'Submit application' }));
    expect(await screen.findByText(/Your application was sent/)).toBeInTheDocument();
    expect(form?.captchaToken).toBeNull();
  });

  it('keeps the form closed without a published notice and shows the server problem', async () => {
    server.use(
      http.get(`${SITE}/jobs/${JOB}`, () => HttpResponse.json(detail)),
      http.get(`${SITE}/consent-notices`, () => HttpResponse.json([])),
    );
    await changeLanguage('vi');
    renderPage(<CareerJobPage jobId={JOB} />);
    expect(await screen.findByText(/chưa được công bố/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Nộp hồ sơ' })).not.toBeInTheDocument();
  });

  it('says so when the job is closed', async () => {
    server.use(
      http.get(`${SITE}/jobs/${JOB}`, () => problem(404, 'not-found')),
      http.get(`${SITE}/consent-notices`, () => HttpResponse.json(notices)),
    );
    await changeLanguage('vi');
    renderPage(<CareerJobPage jobId={JOB} />);
    expect(await screen.findByText('Không tìm thấy vị trí này hoặc vị trí đã đóng.')).toBeInTheDocument();
  });
});

const session = (over: Partial<PortalSession> = {}): PortalSession => ({ session: 's.1', purpose: 'PRIVACY', items: [], ...over });
const consents = (pool: boolean): PortalConsent[] => [
  { purpose: 'APPLICATION_PROCESSING', noticeVersion: 3, titleVi: 'Xử lý hồ sơ', bodyVi: 'Nội dung', consented: true },
  { purpose: 'TALENT_POOL', noticeVersion: 1, titleVi: 'Nguồn ứng viên', bodyVi: 'Nội dung', consented: pool },
];

describe('CandidatePortalPage (NFR-REC-011, BR-REC-059)', () => {
  it('opens the link, rotates the session and lets the candidate withdraw the talent-pool consent', async () => {
    const tokens: string[] = [];
    let decided: unknown;
    server.use(
      http.post(`${PORTAL}/session`, async ({ request }) => {
        tokens.push(((await request.json()) as { token: string }).token);
        return HttpResponse.json(session());
      }),
      http.post(`${PORTAL}/consents`, async ({ request }) => {
        tokens.push(((await request.json()) as { token: string }).token);
        return HttpResponse.json({ session: 's.2', consents: consents(true) });
      }),
      http.post(`${PORTAL}/consents/TALENT_POOL`, async ({ request }) => {
        const body = (await request.json()) as { token: string };
        tokens.push(body.token);
        decided = body;
        return HttpResponse.json({ session: 's.3', consents: consents(false) });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CandidatePortalPage initialToken="link-1" />);
    const card = (await screen.findByText('Keeping my profile in the talent pool')).closest('.ant-card') as HTMLElement;
    expect(within(card).getByText('Given')).toBeInTheDocument();
    await user.click(within(card).getByRole('button', { name: 'Withdraw consent' }));
    expect(await screen.findByText('Updated')).toBeInTheDocument();
    expect(within(card).getByText('Not given')).toBeInTheDocument();
    expect(tokens).toEqual(['link-1', 's.1', 's.2']);
    expect(decided).toMatchObject({ token: 's.2', consent: false });
  });

  it('asks to open the link again when the session expired', async () => {
    server.use(http.post(`${PORTAL}/session`, () => problem(401, 'portal-session-expired')));
    await changeLanguage('vi');
    renderPage(<CandidatePortalPage initialToken="old" />);
    expect(await screen.findByText(/30 phút không thao tác/)).toBeInTheDocument();
  });

  it('answers an offer from an OFFER link', async () => {
    let answer: unknown;
    server.use(
      http.post(`${PORTAL}/session`, () => HttpResponse.json(session({ purpose: 'OFFER' }))),
      http.post(`${PORTAL}/consents`, () => HttpResponse.json({ session: 's.c', consents: consents(false) })),
      http.post(`${PORTAL}/offers`, () =>
        HttpResponse.json({
          session: 's.2',
          offer: {
            id: '018f0000-0000-7000-8000-00000000f0b1',
            offerVersion: 1,
            status: 'SENT',
            openingTitle: 'Lập trình viên Java',
            startDate: '2027-03-01',
            salaryBasis: 'GROSS',
            baseSalaryAmount: 25000000,
            currencyCode: 'VND',
            allowances: [],
            benefits: ['Bảo hiểm sức khỏe'],
            probationDays: 60,
            expiresOn: '2027-02-10',
          },
        }),
      ),
      http.post(`${PORTAL}/offers/018f0000-0000-7000-8000-00000000f0b1/response`, async ({ request }) => {
        answer = await request.json();
        return HttpResponse.json({ session: 's.3', offer: null });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CandidatePortalPage initialToken="offer-link" />);
    expect(await screen.findByText('Bảo hiểm sức khỏe')).toBeInTheDocument();
    expect(screen.getByText('60 days')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Decline' })).toBeDisabled();
    await user.click(screen.getByRole('button', { name: 'Accept the offer' }));
    await waitFor(() => expect(answer).toMatchObject({ token: 's.2', response: 'ACCEPT', declineReasonCode: null }));
  });

  it('declines with the reason OTHER only with a comment (REC-P2C-05)', async () => {
    let answer: unknown;
    server.use(
      http.post(`${PORTAL}/session`, () => HttpResponse.json(session({ purpose: 'OFFER' }))),
      http.post(`${PORTAL}/consents`, () => HttpResponse.json({ session: 's.c', consents: consents(false) })),
      http.post(`${PORTAL}/offers`, () =>
        HttpResponse.json({
          session: 's.2',
          offer: {
            id: '018f0000-0000-7000-8000-00000000f0b1',
            offerVersion: 1,
            status: 'SENT',
            openingTitle: 'Lập trình viên Java',
            startDate: '2027-03-01',
            salaryBasis: 'GROSS',
            baseSalaryAmount: 25000000,
            currencyCode: 'VND',
            allowances: [],
            benefits: [],
            probationDays: 60,
            expiresOn: '2027-02-10',
          },
        }),
      ),
      http.post(`${PORTAL}/offers/018f0000-0000-7000-8000-00000000f0b1/response`, async ({ request }) => {
        answer = await request.json();
        return HttpResponse.json({ session: 's.3', offer: null });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CandidatePortalPage initialToken="offer-link" />);
    await user.click(await screen.findByRole('combobox', { name: 'Reason' }));
    const option = await waitFor(() => {
      const el = document.querySelector('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="Other"]');
      expect(el).not.toBeNull();
      return el as HTMLElement;
    });
    await user.click(option);
    expect(screen.getByText(/a comment is required/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Decline' })).toBeDisabled();
    await user.type(screen.getByLabelText('Comment'), 'Gia đình chuyển vào Đà Nẵng');
    expect(screen.getByRole('button', { name: 'Decline' })).toBeEnabled();
    await user.click(screen.getByRole('button', { name: 'Decline' }));
    await waitFor(() =>
      expect(answer).toMatchObject({ response: 'DECLINE', declineReasonCode: 'OTHER', comment: 'Gia đình chuyển vào Đà Nẵng' }),
    );
  });
});

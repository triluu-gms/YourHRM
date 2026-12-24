import { describe, expect, it, vi } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import './i18n';
import type { InternalJobDetail, InternalJobSummary } from './internalBoardApi';
import { InternalBoardPage } from './InternalBoardPage';

const JOB = '018f0000-0000-7000-8000-00000000c001';
const EMPLOYMENT = '018f0000-0000-7000-8000-00000000e001';

const summary: InternalJobSummary = {
  id: JOB,
  code: 'OP-101',
  titleVi: 'Kế toán tổng hợp',
  titleEn: 'General accountant',
  orgUnitName: 'Phòng Tài chính',
  locationName: 'Hà Nội',
  vacancies: 2,
  validThrough: '2027-01-31T16:59:59Z',
};

const detail: InternalJobDetail = {
  job: summary,
  jdVi: 'Lập báo cáo tài chính hằng tháng.',
  jdEn: 'Monthly financial reports.',
  requirements: '3 năm kinh nghiệm',
  screeningQuestions: [{ code: 'CPA', type: 'YES_NO', textVi: 'Bạn có chứng chỉ CPA?', textEn: 'Do you hold a CPA?' }],
};

/** A multipart part as text (jsdom's Blob has no `text()`). */
function readText(part: FormDataEntryValue | null): Promise<string> {
  if (typeof part === 'string' || part === null) return Promise.resolve(part ?? '');
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result));
    reader.onerror = () => reject(reader.error);
    reader.readAsText(part);
  });
}

/** The board, the detail and the caller's employment; `apply` answers the POST. */
function mockBoard(apply: (request: Request) => Promise<Response> | Response) {
  server.use(
    http.get(`${API}/recruitment/internal-board/jobs`, () => HttpResponse.json([summary])),
    http.get(`${API}/recruitment/internal-board/jobs/:id`, () => HttpResponse.json(detail)),
    http.get(`${API}/people/me/employments`, () =>
      HttpResponse.json([{ employment: { employmentId: EMPLOYMENT, employeeNo: 'NV001', status: 'ACTIVE' } }]),
    ),
    http.post(`${API}/recruitment/internal-board/jobs/:id/apply`, ({ request }) => apply(request)),
  );
}

async function openApply(user: ReturnType<typeof userEvent.setup>, jobTitle: string, viewLabel: string) {
  const row = (await screen.findByText(jobTitle)).closest('tr')!;
  await user.click(within(row).getByRole('button', { name: viewLabel }));
  return screen.findByRole('dialog');
}

describe('internal job board (ESS)', () => {
  it('lists the open internal openings', async () => {
    mockBoard(() => HttpResponse.json({}, { status: 500 }));
    await changeLanguage('vi');
    renderPage(<InternalBoardPage />, { path: '/recruitment/internal-board' });

    const row = (await screen.findByText('Kế toán tổng hợp')).closest('tr')!;
    expect(within(row).getByText('OP-101')).toBeInTheDocument();
    expect(within(row).getByText('Phòng Tài chính')).toBeInTheDocument();
    expect(within(row).getByText('Hà Nội')).toBeInTheDocument();
    expect(screen.getByText('Bảng tin tuyển dụng nội bộ')).toBeInTheDocument();
  }, 30_000);

  it('applies with the own employment, the screening answer and the CV', async () => {
    let application: unknown;
    let cvName: string | undefined;
    // read the multipart parts as the page builds them: jsdom's Blob parts do not survive Node's FormData in MSW
    const realFetch = globalThis.fetch;
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      if (init?.body instanceof FormData && String(input).endsWith('/apply')) {
        application = JSON.parse(await readText(init.body.get('application')));
        cvName = (init.body.get('cv') as File | null)?.name;
      }
      return realFetch(input, init);
    });
    mockBoard(() =>
      HttpResponse.json({ applicationId: '018f0000-0000-7000-8000-00000000d001', duplicate: false }, { status: 201 }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<InternalBoardPage />, { path: '/recruitment/internal-board' });

    const drawer = await openApply(user, 'General accountant', 'View and apply');
    expect(await within(drawer).findByText('Monthly financial reports.')).toBeInTheDocument();
    await user.click(within(drawer).getByLabelText('Yes'));
    const input = drawer.querySelector('input[type="file"]') as HTMLInputElement;
    await user.upload(input, new File(['%PDF-1.4'], 'cv.pdf', { type: 'application/pdf' }));
    await user.click(within(drawer).getByRole('button', { name: 'Apply' }));

    await waitFor(() => expect(application).toBeDefined());
    expect(application).toEqual({ employmentId: EMPLOYMENT, screeningAnswers: [{ code: 'CPA', answer: true }] });
    expect(cvName).toBe('cv.pdf');
    expect(await screen.findByText('Your application has been submitted. The recruitment team will contact you.')).toBeInTheDocument();
    spy.mockRestore();
  }, 30_000);

  it('refuses a CV over 20MB before sending it (D-rec-r4-dev2-03)', async () => {
    let posts = 0;
    mockBoard(() => {
      posts += 1;
      return HttpResponse.json({}, { status: 201 });
    });
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<InternalBoardPage />, { path: '/recruitment/internal-board' });

    const row = (await screen.findByText('Kế toán tổng hợp')).closest('tr')!;
    await user.click(within(row).getAllByRole('button')[0]!);
    const drawer = await screen.findByRole('dialog');
    const input = drawer.querySelector('input[type="file"]') as HTMLInputElement;
    const big = new File(['x'], 'cv-lon.pdf', { type: 'application/pdf' });
    Object.defineProperty(big, 'size', { value: 20 * 1024 * 1024 + 1 });
    await user.upload(input, big);

    expect(await screen.findByText('Tệp tải lên quá lớn: vượt giới hạn 20 MB. Hãy chọn tệp nhỏ hơn hoặc tải từng tệp.')).toBeInTheDocument();
    expect(within(drawer).queryByText('cv-lon.pdf')).not.toBeInTheDocument();
    expect(posts).toBe(0);
  }, 30_000);

  it('409 already-applied shows its own message in Vietnamese', async () => {
    mockBoard(() =>
      HttpResponse.json(
        { status: 409, code: 'already-applied', detail: 'You already applied to this job', applicationId: 'x' },
        { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
      ),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<InternalBoardPage />, { path: '/recruitment/internal-board' });

    const drawer = await openApply(user, 'Kế toán tổng hợp', 'Xem và ứng tuyển');
    await within(drawer).findByText('Lập báo cáo tài chính hằng tháng.');
    await user.click(within(drawer).getByRole('button', { name: 'Nộp hồ sơ' }));

    expect(await within(drawer).findByText('Bạn đã ứng tuyển vị trí này')).toBeInTheDocument();
    // not the HR-side wording registered for the same code by the candidates area
    expect(within(drawer).queryByText('Ứng viên đã ứng tuyển vị trí này.')).not.toBeInTheDocument();
  }, 30_000);
});

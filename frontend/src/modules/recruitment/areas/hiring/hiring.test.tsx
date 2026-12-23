import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import './i18n';
import type { Handoff, MyReferral } from './api';
import { MyReferralsPage } from './MyReferralsPage';
import { HiringReportsPage } from './HiringReportsPage';
import { HandoffsPage } from './HandoffsPage';

const OPENING = '018f0000-0000-7000-8000-00000000a001';

const mine: MyReferral[] = [
  { id: '018f0000-0000-7000-8000-00000000b001', candidateName: 'Lê Văn An', openingTitle: 'Kế toán', submittedAt: '2026-12-01T03:00:00Z', stage: 'IN_PROCESS', bonusAmount: null },
];

describe('hiring area', () => {
  it('ESS: shows only the coarse stage and submits a referral with a contact', async () => {
    let submitted: unknown;
    server.use(
      http.get(`${API}/recruitment/referrals/mine`, () => HttpResponse.json(mine)),
      http.get(`${API}/recruitment/internal-board/jobs`, () =>
        HttpResponse.json([{ id: OPENING, code: 'OP-001', titleVi: 'Kế toán tổng hợp' }]),
      ),
      http.post(`${API}/recruitment/referrals`, async ({ request }) => {
        submitted = await request.json();
        return HttpResponse.json({ ...mine[0], id: '018f0000-0000-7000-8000-00000000b002', stage: 'SUBMITTED' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyReferralsPage />, { path: '/recruitment/my-referrals' });

    const row = (await screen.findByText('Lê Văn An')).closest('tr')!;
    expect(within(row).getByText('In process')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Refer a candidate' }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText('Job opening'));
    await user.click(await screen.findByText('OP-001 · Kế toán tổng hợp'));
    await user.type(within(drawer).getByLabelText('Full name of the referred person'), 'Phạm Thị Hoa');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    expect(await within(drawer).findByText('An e-mail or a phone is required')).toBeInTheDocument();

    await user.type(within(drawer).getByLabelText('Phone'), '0901234567');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(submitted).toBeDefined());
    expect(submitted).toMatchObject({ jobOpeningId: OPENING, fullName: 'Phạm Thị Hoa', phone: '0901234567' });
  }, 30_000);

  it('R-11: hides counts of groups below the minimum size', async () => {
    server.use(
      http.get(`${API}/recruitment/reports/:code`, ({ params }) =>
        HttpResponse.json({
          code: params.code,
          from: '2026-01-01',
          to: '2026-12-23',
          totals: { hires: 12 },
          rows: [
            { dimension: 'GENDER', value: 'F', count: 8, suppressed: false },
            { dimension: 'GENDER', value: 'X', count: null, suppressed: true },
          ],
          notes: [],
        }),
      ),
    );
    await changeLanguage('en');
    renderPage(<HiringReportsPage />, { path: '/recruitment/hiring-reports' });

    expect(await screen.findByText('8')).toBeInTheDocument();
    expect(screen.getByText('< 5 (hidden)')).toBeInTheDocument();
    expect(screen.getByText('12')).toBeInTheDocument();
  }, 30_000);

  it('R-13: switches quality of hire from source to recruiter', async () => {
    const seen: { code: string; dimension: string | null }[] = [];
    server.use(
      http.get(`${API}/recruitment/reports/:code`, ({ params, request }) => {
        const dimension = new URL(request.url).searchParams.get('dimension');
        seen.push({ code: String(params.code), dimension });
        const rows =
          dimension === 'recruiter'
            ? [
                { recruiter_id: '018f0000-0000-7000-8000-00000000d001', recruiter_name: 'Trần Thu Hà', hires: 2, probation_pass_pct: 100 },
                { recruiter_id: null, recruiter_name: null, hires: 1, probation_pass_pct: null },
              ]
            : [{ source: 'TOPCV', hires: 3, probation_pass_pct: 66.7 }];
        return HttpResponse.json({ code: 'R-13', from: '2026-01-01', to: '2026-12-23', totals: {}, rows, notes: [] });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<HiringReportsPage />, { path: '/recruitment/hiring-reports' });

    // the switch is only offered for R-13
    const reportSelect = await screen.findByRole('combobox', { name: 'Report' });
    expect(screen.queryByRole('combobox', { name: 'Group by' })).not.toBeInTheDocument();
    await user.click(reportSelect);
    await user.click(await screen.findByText('R-13 Quality of hire'));
    expect(await screen.findByText('TOPCV')).toBeInTheDocument();
    expect(seen.at(-1)).toEqual({ code: 'quality-of-hire', dimension: 'source' });

    await user.click(screen.getByRole('combobox', { name: 'Group by' }));
    await user.click(await screen.findByText('Recruiter'));
    expect(await screen.findByText('Trần Thu Hà')).toBeInTheDocument();
    expect(screen.getByText('No recruiter')).toBeInTheDocument();
    expect(screen.queryByText('recruiter_id')).not.toBeInTheDocument();
    expect(seen.at(-1)).toEqual({ code: 'quality-of-hire', dimension: 'recruiter' });
    expect(seen.filter((r) => r.code !== 'quality-of-hire').every((r) => r.dimension === null)).toBe(true);
  }, 30_000);

  it('lists failed and pending hand-offs with the People error', async () => {
    const seen: URLSearchParams[] = [];
    const failed = {
      id: '018f0000-0000-7000-8000-00000000c001',
      handoffType: 'NEW_HIRE',
      candidateName: 'Ngô Minh Tú',
      peopleStatus: 'FAILED',
      peopleErrorCode: 'POSITION_FULL',
      peopleErrorMessage: 'Position has no free headcount',
      startDate: '2027-01-04',
      resendCount: 1,
      amendSeq: 0,
      createdAt: '2026-12-20T02:00:00Z',
    } as unknown as Handoff;
    server.use(
      http.get(`${API}/recruitment/hire-handoffs`, ({ request }) => {
        seen.push(new URL(request.url).searchParams);
        return HttpResponse.json([failed]);
      }),
    );
    await changeLanguage('en');
    renderPage(<HandoffsPage />, { path: '/recruitment/hire-handoffs' });

    const row = (await screen.findByText('Ngô Minh Tú')).closest('tr')!;
    expect(within(row).getByText('Failed')).toBeInTheDocument();
    expect(within(row).getByText('Position has no free headcount')).toBeInTheDocument();
    expect(seen[0]!.getAll('status').join(',')).toContain('FAILED');
  }, 30_000);
});

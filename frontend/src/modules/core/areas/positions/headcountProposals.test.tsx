import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { meFixture } from '@/test/fixtures';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { HeadcountProposal } from './api';
import { HeadcountProposalsPage, prefillFromLine } from './HeadcountProposalsPage';

const LE = '018f0000-0000-7000-8000-000000000ea1';
const PROPOSAL = '018f0000-0000-7000-8000-000000000ea2';
const LINE_A = '018f0000-0000-7000-8000-000000000ea3';
const LINE_B = '018f0000-0000-7000-8000-000000000ea4';
const LINE_C = '018f0000-0000-7000-8000-000000000ea5';
const ORG_UNIT = '018f0000-0000-7000-8000-000000000ec1';
const JOB_TITLE = '018f0000-0000-7000-8000-000000000ec2';
const GRADE = '018f0000-0000-7000-8000-000000000ec3';

const meWith = (...codes: string[]) => ({
  ...meFixture,
  permissions: [
    ...meFixture.permissions,
    ...codes.map((code) => ({
      code,
      scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }],
    })),
  ],
});

const proposal: HeadcountProposal = {
  id: PROPOSAL,
  planId: '018f0000-0000-7000-8000-000000000ea6',
  planCode: 'FY2027',
  planVersion: 2,
  legalEntityId: LE,
  legalEntityCode: 'HQ',
  effectiveDate: '2027-01-01',
  periodEnd: '2027-12-31',
  status: 'PENDING',
  createdAt: '2026-12-23T03:00:00Z',
  lineCount: 3,
  changeCount: 2,
  version: 4,
  lines: [
    {
      id: LINE_A, planLineId: '018f0000-0000-7000-8000-000000000eb1', orgUnitName: 'Phòng Kinh doanh',
      positionId: '018f0000-0000-7000-8000-000000000eb2', positionCode: 'SALES-REP', positionTitle: 'Nhân viên',
      plannedHc: 3, plannedFte: 3, currentFte: 1, status: 'PENDING',
    },
    {
      id: LINE_B, planLineId: '018f0000-0000-7000-8000-000000000eb3', orgUnitName: 'Phòng Kinh doanh',
      positionId: '018f0000-0000-7000-8000-000000000eb4', positionCode: 'SALES-LEAD', positionTitle: 'Trưởng nhóm',
      plannedHc: 1, plannedFte: 1.5, currentFte: 1, status: 'PENDING',
    },
    {
      id: LINE_C, planLineId: '018f0000-0000-7000-8000-000000000eb5', orgUnitId: ORG_UNIT, orgUnitName: 'Phòng Kinh doanh',
      proposedPositionRef: 'NEW-ANALYST', plannedHc: 2, plannedFte: 1.5, status: 'NO_POSITION',
      jobTitleId: JOB_TITLE, gradeId: GRADE,
    },
  ],
};

const handlers = (codes: string[]) => [
  http.get(`${API}/core/me`, () => HttpResponse.json(meWith(...codes))),
  http.get(`${API}/core/headcount-proposals`, () => HttpResponse.json([{ ...proposal, lines: [] }])),
  http.get(`${API}/core/headcount-proposals/${PROPOSAL}`, () => HttpResponse.json(proposal)),
];

describe('HeadcountProposalsPage', () => {
  it('lists proposals and applies the selected lines with the proposal version', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...handlers(['core.position.view', 'core.position.update']),
      http.post(`${API}/core/headcount-proposals/${PROPOSAL}/apply`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...proposal, status: 'APPLIED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<HeadcountProposalsPage />, { path: '/core/positions/headcount-proposals' });

    const row = (await screen.findByText('FY2027 v2')).closest('tr')!;
    expect(within(row).getByText('2 of 3 lines')).toBeInTheDocument();
    expect(within(row).getByText('Pending')).toBeInTheDocument();

    await user.click(within(row).getByRole('button', { name: 'Review FY2027' }));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('New position NEW-ANALYST')).toBeInTheDocument();
    expect(within(drawer).getByText('No position')).toBeInTheDocument();

    const lineRow = within(drawer).getByText('SALES-REP').closest('tr')!;
    await user.click(within(lineRow).getByRole('checkbox'));
    await user.click(within(drawer).getByRole('button', { name: 'Apply selected' }));
    await waitFor(() => expect(body).toBeDefined());
    expect(body!.version).toBe(4);
    expect(body!.lineIds).toEqual([LINE_A]);
  }, 30_000);

  it('needs a reason to dismiss and hides the decisions without the update permission', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...handlers(['core.position.view', 'core.position.update']),
      http.post(`${API}/core/headcount-proposals/${PROPOSAL}/dismiss`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...proposal, status: 'DISMISSED' });
      }),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<HeadcountProposalsPage proposalId={PROPOSAL} />, {
      path: `/core/positions/headcount-proposals/${PROPOSAL}`,
    });

    const drawer = await screen.findByRole('dialog');
    await user.click(await within(drawer).findByRole('button', { name: 'Bỏ qua' }));
    const modal = (await screen.findAllByRole('dialog')).at(-1)!;
    await user.click(within(modal).getByRole('button', { name: 'Bỏ qua' }));
    expect(await within(modal).findByText('Nhập lý do.')).toBeInTheDocument();
    await user.type(within(modal).getByLabelText('Lý do bỏ qua'), 'Chờ ngân sách');
    await user.click(within(modal).getByRole('button', { name: 'Bỏ qua' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Chờ ngân sách', version: 4 }));
  }, 30_000);

  it('shows a read-only proposal to a viewer', async () => {
    server.use(...handlers(['core.position.view']));
    await changeLanguage('en');
    renderPage(<HeadcountProposalsPage proposalId={PROPOSAL} />, {
      path: `/core/positions/headcount-proposals/${PROPOSAL}`,
    });
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('SALES-REP')).toBeInTheDocument();
    expect(within(drawer).queryByRole('button', { name: 'Apply all changes' })).not.toBeInTheDocument();
    expect(within(drawer).queryByRole('checkbox')).not.toBeInTheDocument();
  }, 20_000);

  it('opens the position form prefilled from a NO_POSITION line and creates it only when saved (CORE-P2-32)', async () => {
    let created: Record<string, unknown> | undefined;
    server.use(
      ...handlers(['core.position.view', 'core.position.update', 'core.position.create']),
      http.post(`${API}/core/positions`, async ({ request }) => {
        created = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ id: '018f0000-0000-7000-8000-000000000ec9' }, { status: 201 });
      }),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<HeadcountProposalsPage proposalId={PROPOSAL} />, {
      path: `/core/positions/headcount-proposals/${PROPOSAL}`,
    });

    const drawer = await screen.findByRole('dialog');
    const lineRow = (await within(drawer).findByText('Vị trí mới NEW-ANALYST')).closest('tr')!;
    // only the NO_POSITION line offers it
    expect(within(drawer).getAllByRole('button', { name: /Tạo vị trí/ })).toHaveLength(1);
    await user.click(within(lineRow).getByRole('button', { name: 'Tạo vị trí cho NEW-ANALYST' }));

    const notice = await screen.findByTestId('position-prefill-notice');
    expect(notice).toHaveTextContent(/dòng kế hoạch nhân sự NEW-ANALYST/);
    expect(screen.getByDisplayValue('NEW-ANALYST')).toBeInTheDocument();
    expect(screen.getByDisplayValue('1.50')).toBeInTheDocument();
    expect(screen.getByDisplayValue('01/01/2027')).toBeInTheDocument();
    expect(created).toBeUndefined(); // nothing is created until the admin saves

    const form = (await screen.findAllByRole('dialog')).at(-1)!;
    await user.click(within(form).getByRole('button', { name: /Lưu|Tạo/ }));
    await waitFor(() => expect(created).toBeDefined());
    expect(created).toMatchObject({
      code: 'NEW-ANALYST',
      validFrom: '2027-01-01',
      attributes: { orgUnitId: ORG_UNIT, jobTitleId: JOB_TITLE, gradeMinId: GRADE, gradeMaxId: GRADE, fteBudget: 1.5, status: 'ACTIVE' },
    });
  }, 40_000);

  it('hides "Create position" without the create permission and maps a line to the form values', async () => {
    server.use(...handlers(['core.position.view', 'core.position.update']));
    await changeLanguage('en');
    renderPage(<HeadcountProposalsPage proposalId={PROPOSAL} />, {
      path: `/core/positions/headcount-proposals/${PROPOSAL}`,
    });
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('New position NEW-ANALYST')).toBeInTheDocument();
    expect(within(drawer).queryByRole('button', { name: /Create position/ })).not.toBeInTheDocument();

    expect(prefillFromLine(proposal.lines[2]!)).toEqual({
      code: 'NEW-ANALYST', orgUnitId: ORG_UNIT, jobTitleId: JOB_TITLE, gradeId: GRADE, fteBudget: 1.5, sourceRef: 'NEW-ANALYST',
    });
    expect(prefillFromLine({ ...proposal.lines[2]!, proposedPositionRef: 'Chuyên viên phân tích' }).code).toBeUndefined();
  }, 20_000);
});

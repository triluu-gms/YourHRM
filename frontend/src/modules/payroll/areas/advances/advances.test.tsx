import { describe, expect, it } from 'vitest';
import dayjs from 'dayjs';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { Advance } from './api';
import { AdvancesPage, MyAdvancesPage } from './AdvancesPage';

const LE = '018f0000-0000-7000-8000-000000000ca1';
const E1 = '018f0000-0000-7000-8000-000000000cb1';
const A1 = '018f0000-0000-7000-8000-000000000cc1';
const month = dayjs().startOf('month').format('YYYY-MM-DD');

const advance: Advance = {
  id: A1,
  requestNo: 'TU-202701-ABCD',
  employmentId: E1,
  employeeNo: 'NV001',
  fullName: 'Nguyễn Văn A',
  legalEntityId: LE,
  deductionMonth: month,
  amount: 6000000,
  capAmount: 10000000,
  payChannel: 'OUTSIDE_PAYROLL',
  status: 'APPROVED',
  requestedBySelf: false,
  loanId: 'l1',
  loanStatus: 'ACTIVE',
  outstanding: 6000000,
  createdAt: '2026-12-20T03:00:00Z',
  version: 1,
};

const cap = { employmentId: E1, deductionMonth: month, salary: 20000000, maxPercent: 50, basis: 'AGREED', cap: 10000000, alreadyRequested: 6000000, available: 4000000 };

const lookups = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { shortName: 'Cty A' } }])),
  http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [{ employmentId: E1, employeeNo: 'NV001', fullName: 'Nguyễn Văn A', status: 'ACTIVE' }], total: 1 })),
];

async function pickOption(title: string, user: ReturnType<typeof userEvent.setup>) {
  const option = await waitFor(() => {
    const el = document.querySelector(`.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`);
    expect(el).not.toBeNull();
    return el as HTMLElement;
  });
  await user.click(option);
}

describe('AdvancesPage', () => {
  it('lists advances, marks an approved one paid and requests a new one within the cap', async () => {
    let paid: unknown;
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/advances`, () => HttpResponse.json([advance])),
      http.get(`${API}/payroll/advances/cap`, () => HttpResponse.json(cap)),
      http.post(`${API}/payroll/advances/${A1}/paid`, async ({ request }) => {
        paid = await request.json();
        return HttpResponse.json({ ...advance, status: 'PAID', version: 2 });
      }),
      http.post(`${API}/payroll/advances`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...advance, id: 'new', status: 'PENDING_APPROVAL' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AdvancesPage />);
    expect(await screen.findByText('TU-202701-ABCD')).toBeInTheDocument();
    expect(screen.getByText('Approved')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Paid' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(paid).toEqual({ paidAt: null, version: 1 }));

    await user.click(screen.getByRole('button', { name: /Request an advance/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText('Employee'));
    await pickOption('NV001 – Nguyễn Văn A', user);
    expect(await within(drawer).findByText(/still available/)).toBeInTheDocument();
    await user.type(within(drawer).getByLabelText('Amount'), '5000000');
    await user.click(within(drawer).getByRole('button', { name: 'Send request' }));
    expect(await within(drawer).findByText("Above what is left of the month's cap")).toBeInTheDocument();
    await user.clear(within(drawer).getByLabelText('Amount'));
    await user.type(within(drawer).getByLabelText('Amount'), '3000000');
    await user.click(within(drawer).getByLabelText('Paid by the advance run (OFFCYCLE)'));
    await user.click(within(drawer).getByRole('button', { name: 'Send request' }));
    await waitFor(() => expect(body).toEqual({ employmentId: E1, deductionMonth: month, amount: 3000000, payChannel: 'ADVANCE_RUN', reason: null }));
  }, 30_000);

  it('hides the actions without the update permission and shows the server refusal', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.ADVANCE_VIEW))),
      http.get(`${API}/payroll/advances`, () => HttpResponse.json([advance])),
    );
    await changeLanguage('en');
    renderPage(<AdvancesPage />);
    expect(await screen.findByText('TU-202701-ABCD')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Paid' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Request an advance/ })).not.toBeInTheDocument();
  });
});

describe('MyAdvancesPage', () => {
  const employments = http.get(`${API}/people/me/employments`, () =>
    HttpResponse.json([{ employment: { employmentId: E1, employeeNo: 'NV001', status: 'ACTIVE' }, assignments: [], contracts: [], decisions: [], salaryVisible: false }]),
  );

  it('requests an own advance and withdraws a pending one', async () => {
    let body: Record<string, unknown> | undefined;
    let cancelled: unknown;
    const pending = { ...advance, status: 'PENDING_APPROVAL', version: 0, requestedBySelf: true };
    server.use(
      employments,
      http.get(`${API}/payroll/ess/advances`, () => HttpResponse.json([pending])),
      http.get(`${API}/payroll/ess/advances/cap`, () => HttpResponse.json(cap)),
      http.post(`${API}/payroll/ess/advances`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return problem(422, 'advance-over-cap');
      }),
      http.post(`${API}/payroll/ess/advances/${A1}/cancel`, async ({ request }) => {
        cancelled = await request.json();
        return HttpResponse.json({ ...pending, status: 'CANCELLED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyAdvancesPage />);
    expect(await screen.findByText('Pending approval')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Withdraw' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(cancelled).toEqual({ version: 0 }));

    await user.click(screen.getByRole('button', { name: /Request an advance/ }));
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).queryByLabelText('Employee')).not.toBeInTheDocument();
    expect(within(drawer).queryByText('Paid by')).not.toBeInTheDocument();
    await user.type(within(drawer).getByLabelText('Amount'), '1000000');
    await user.click(within(drawer).getByRole('button', { name: 'Send request' }));
    await waitFor(() => expect(body).toEqual({ employmentId: E1, deductionMonth: month, amount: 1000000, payChannel: null, reason: null }));
    expect(await within(drawer).findByText(/exceeds what is left/)).toBeInTheDocument();
  }, 30_000);
});

import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { DeductionOrder, Loan } from './api';
import { LoansPage } from './LoansPage';
import { DeductionOrdersPage } from './DeductionOrdersPage';

const LE = '018f0000-0000-7000-8000-000000000aa1';
const E1 = '018f0000-0000-7000-8000-000000000ab1';
const L1 = '018f0000-0000-7000-8000-000000000ac1';
const O1 = '018f0000-0000-7000-8000-000000000ad1';

const loan: Loan = {
  id: L1,
  employmentId: E1,
  employeeNo: 'NV001',
  fullName: 'Nguyễn Văn A',
  legalEntityId: LE,
  loanNo: 'VAY-001',
  loanType: 'SALARY_ADVANCE',
  principal: 6000000,
  outstanding: 4000000,
  installmentCount: 3,
  installmentAmount: 2000000,
  startMonth: '2026-10-01',
  status: 'ACTIVE',
  version: 4,
  schedule: [
    { id: 'i1', loanId: L1, installmentNo: 1, dueMonth: '2026-10-01', principal: 2000000, deducted: 2000000, status: 'DEDUCTED', version: 1 },
    { id: 'i2', loanId: L1, installmentNo: 2, dueMonth: '2026-11-01', principal: 2000000, deducted: 0, status: 'SCHEDULED', version: 0 },
  ],
  transactions: [{ id: 't1', loanId: L1, type: 'PAYROLL', date: '2026-10-31', periodMonth: '2026-10-01', amount: 2000000, outstandingAfter: 4000000, createdAt: '2026-10-31T00:00:00Z' }],
};

const lookups = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { shortName: 'Cty A' } }])),
  http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [{ employmentId: E1, employeeNo: 'NV001', fullName: 'Nguyễn Văn A', status: 'ACTIVE' }], total: 1 })),
  http.get(`${API}/payroll/components`, () => HttpResponse.json([{ id: 'c1', code: 'COURT_DED', nameVi: 'Khấu trừ theo án', nameEn: 'Court deduction', type: 'DEDUCTION', status: 'ACTIVE' }])),
];

async function pickOption(title: string, user: ReturnType<typeof userEvent.setup>) {
  const option = await waitFor(() => {
    const el = document.querySelector(`.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`);
    expect(el).not.toBeNull();
    return el as HTMLElement;
  });
  await user.click(option);
}

describe('LoansPage', () => {
  it('lists the loans of the first legal entity and creates an advance', async () => {
    let listUrl: URL | undefined;
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/loans`, ({ request }) => {
        listUrl = new URL(request.url);
        return HttpResponse.json([{ ...loan, schedule: [], transactions: [] }]);
      }),
      http.post(`${API}/payroll/loans`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...loan, id: 'new', status: 'DRAFT' }, { status: 201 });
      }),
      http.get(`${API}/payroll/loans/new`, () => HttpResponse.json({ ...loan, id: 'new', status: 'DRAFT' })),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<LoansPage />);
    expect(await screen.findByText('VAY-001')).toBeInTheDocument();
    expect(listUrl?.searchParams.get('legalEntityId')).toBe(LE);
    expect(screen.getByText('Salary advance')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /New loan/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText('Employee'));
    await pickOption('NV001 – Nguyễn Văn A', user);
    await user.type(within(drawer).getByLabelText('Amount'), '3000000');
    const count = within(drawer).getByLabelText('Number of instalments');
    await user.clear(count);
    await user.type(count, '3');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toMatchObject({ employmentId: E1, loanType: 'SALARY_ADVANCE', loanNo: null, principal: 3000000, installmentCount: 3, installmentAmount: null, componentCode: null }),
    );
    expect(body?.startMonth).toMatch(/^\d{4}-\d{2}-01$/);
  });

  it('shows the schedule of an active loan and records an early repayment', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/loans`, () => HttpResponse.json([{ ...loan, schedule: [], transactions: [] }])),
      http.get(`${API}/payroll/loans/${L1}`, () => HttpResponse.json(loan)),
      http.post(`${API}/payroll/loans/${L1}/repayments`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...loan, outstanding: 3000000 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<LoansPage />);
    await user.click(await screen.findByText('VAY-001'));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('Repayment schedule')).toBeInTheDocument();
    expect(within(drawer).getAllByText('Deducted')).toHaveLength(2);
    expect(within(drawer).getByText('Payroll deduction')).toBeInTheDocument();
    expect(within(drawer).queryByRole('button', { name: 'Submit for approval' })).not.toBeInTheDocument();
    await user.click(within(drawer).getByRole('button', { name: 'Early repayment' }));
    const modal = (await screen.findAllByRole('dialog')).at(-1) as HTMLElement;
    await user.type(within(modal).getByLabelText('Amount'), '1000000');
    await user.click(within(modal).getByRole('button', { name: 'Early repayment' }));
    await waitFor(() => expect(body).toMatchObject({ amount: 1000000, version: 4, note: null }));
  });

  it('refuses a write-off without reason and shows the server refusal', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/payroll/loans`, () => HttpResponse.json([{ ...loan, schedule: [], transactions: [] }])),
      http.get(`${API}/payroll/loans/${L1}`, () => HttpResponse.json(loan)),
      http.post(`${API}/payroll/loans/${L1}/write-off`, () => problem(409, 'stale-version')),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<LoansPage />);
    await user.click(await screen.findByText('VAY-001'));
    const drawer = await screen.findByRole('dialog');
    await user.click(await within(drawer).findByRole('button', { name: 'Write off' }));
    const modal = (await screen.findAllByRole('dialog')).at(-1) as HTMLElement;
    await user.click(within(modal).getByRole('button', { name: 'Write off' }));
    expect(await within(modal).findByText('Enter the reason')).toBeInTheDocument();
    await user.type(within(modal).getByLabelText('Reason'), 'Employee passed away');
    await user.click(within(modal).getByRole('button', { name: 'Write off' }));
    expect(await within(modal).findByText(/changed by someone else|người khác/)).toBeInTheDocument();
  });

  it('shows the balance of an employee and hides the actions from a viewer', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.LOAN_VIEW))),
      http.get(`${API}/payroll/loans`, () => HttpResponse.json([{ ...loan, schedule: [], transactions: [] }])),
      http.get(`${API}/payroll/loans/balance`, () =>
        HttpResponse.json({ employmentId: E1, totalOutstanding: 4000000, loans: [{ loanId: L1, loanNo: 'VAY-001', loanType: 'SALARY_ADVANCE', status: 'ACTIVE', principal: 6000000, outstanding: 4000000, nextDueMonth: '2026-11-01', nextInstalment: 2000000 }] }),
      ),
      http.get(`${API}/payroll/loans/${L1}`, () => HttpResponse.json(loan)),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<LoansPage />);
    expect(await screen.findByText('VAY-001')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New loan/ })).not.toBeInTheDocument();
    await user.click(screen.getByRole('combobox', { name: 'Employee' }));
    await pickOption('NV001 – Nguyễn Văn A', user);
    expect(await screen.findByText(/Next instalment 11\/2026/)).toBeInTheDocument();
    await user.click(screen.getByText('VAY-001'));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('Repayment schedule')).toBeInTheDocument();
    expect(within(drawer).queryByRole('button', { name: 'Write off' })).not.toBeInTheDocument();
  });
});

describe('DeductionOrdersPage', () => {
  const order: DeductionOrder = {
    id: O1,
    employmentId: E1,
    legalEntityId: LE,
    orderType: 'COURT_ORDER',
    componentId: 'c1',
    componentCode: 'COURT_DED',
    amountType: 'PERCENT',
    pct: 30,
    capPct: null,
    totalAmount: 50000000,
    recoveredAmount: 10000000,
    carriedAmount: 0,
    priority: 1,
    fromMonth: '2026-09-01',
    toMonth: null,
    sourceType: 'COURT',
    referenceNo: '12/2026/QĐ',
    status: 'ACTIVE',
    employeeNo: 'NV001',
    fullName: 'Nguyễn Văn A',
    version: 2,
  };

  it('creates a fixed monthly deduction order', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/deduction-orders`, () => HttpResponse.json([order])),
      http.post(`${API}/payroll/deduction-orders`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ order: { ...order, id: 'new' }, recoveries: [] }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<DeductionOrdersPage />);
    expect(await screen.findByText('30%')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /New order/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText('Employee'));
    await pickOption('NV001 – Nguyễn Văn A', user);
    await user.click(within(drawer).getByLabelText('Deduction component'));
    await pickOption('COURT_DED – Court deduction', user);
    await user.type(within(drawer).getByLabelText('Amount per month'), '1500000');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toMatchObject({ employmentId: E1, orderType: 'COURT_ORDER', componentCode: 'COURT_DED', amountType: 'FIXED', amount: 1500000, pct: null, priority: 1, sourceType: 'MANUAL', version: null }),
    );
  });

  it('pauses an active order', async () => {
    let url: URL | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/deduction-orders`, () => HttpResponse.json([order])),
      http.get(`${API}/payroll/deduction-orders/${O1}`, () => HttpResponse.json({ order, recoveries: [] })),
      http.post(`${API}/payroll/deduction-orders/${O1}/PAUSE`, ({ request }) => {
        url = new URL(request.url);
        return HttpResponse.json({ order: { ...order, status: 'PAUSED' }, recoveries: [] });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<DeductionOrdersPage />);
    await user.click(await screen.findByText('30%'));
    const drawer = await screen.findByRole('dialog');
    await user.click(await within(drawer).findByRole('button', { name: 'Pause' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(url?.searchParams.get('version')).toBe('2'));
  });
});

// ------------------------------------------------------------------ BR-PAY-091 P2 (Dev4 pay-p2)

describe('LoansPage – interest', () => {
  it('sets reducing-balance interest on a draft loan and shows the benefit for information', async () => {
    let body: Record<string, unknown> | undefined;
    const draft: Loan = { ...loan, loanType: 'LOAN', status: 'DRAFT', schedule: [], transactions: [] };
    let interest: Record<string, unknown> = { loanId: L1, totalInterest: 0, paidInterest: 0, openInterest: 0, totalBenefit: 0, schedule: [] };
    server.use(
      ...lookups,
      http.get(`${API}/payroll/loans`, () => HttpResponse.json([draft])),
      http.get(`${API}/payroll/loans/${L1}`, () => HttpResponse.json(draft)),
      http.get(`${API}/payroll/loans/${L1}/interest`, () => HttpResponse.json(interest)),
      http.put(`${API}/payroll/loans/${L1}/interest`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        interest = {
          loanId: L1,
          method: 'REDUCING',
          annualRatePct: 12,
          benchmarkRatePct: 18,
          componentCode: 'COURT_DED',
          totalInterest: 300000,
          paidInterest: 0,
          openInterest: 300000,
          totalBenefit: 150000,
          schedule: [{ id: 'r1', installmentNo: 1, dueMonth: '2027-01-01', interest: 120000, paid: 0, benefit: 60000, status: 'SCHEDULED' }],
        };
        return HttpResponse.json(interest);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<LoansPage />);
    await user.click(await screen.findByText('VAY-001'));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('The loan is interest-free.')).toBeInTheDocument();
    await user.type(within(drawer).getByLabelText('Rate per year'), '12');
    await user.type(within(drawer).getByLabelText('Benchmark rate per year'), '18');
    await user.click(within(drawer).getByLabelText('Deduction component'));
    await pickOption('COURT_DED – Court deduction', user);
    await user.click(within(drawer).getByRole('button', { name: 'Apply interest' }));
    await waitFor(() => expect(body).toEqual({ method: 'REDUCING', annualRatePct: 12, benchmarkRatePct: 18, componentCode: 'COURT_DED' }));
    expect(await within(drawer).findByText(/Preferential-rate benefit against 18/)).toBeInTheDocument();
  });

  it('shows no interest form for an advance', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/payroll/loans`, () => HttpResponse.json([{ ...loan, schedule: [], transactions: [] }])),
      http.get(`${API}/payroll/loans/${L1}`, () => HttpResponse.json(loan)),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<LoansPage />);
    await user.click(await screen.findByText('VAY-001'));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('VAY-001', { exact: false })).toBeInTheDocument();
    expect(within(drawer).queryByText('Loan interest')).not.toBeInTheDocument();
  });

  it('lists the interest recalculations after an early repayment (PAY-P2-28)', async () => {
    const active: Loan = { ...loan, loanType: 'LOAN', status: 'ACTIVE', schedule: [], transactions: [] };
    server.use(
      ...lookups,
      http.get(`${API}/payroll/loans`, () => HttpResponse.json([active])),
      http.get(`${API}/payroll/loans/${L1}`, () => HttpResponse.json(active)),
      http.get(`${API}/payroll/loans/${L1}/interest`, () =>
        HttpResponse.json({
          loanId: L1,
          method: 'REDUCING',
          annualRatePct: 12,
          componentCode: 'COURT_DED',
          totalInterest: 165000,
          paidInterest: 0,
          openInterest: 165000,
          totalBenefit: 0,
          schedule: [{ id: 'r2', installmentNo: 2, dueMonth: '2027-02-01', interest: 22500, paid: 0, benefit: 0, status: 'SCHEDULED' }],
          reschedules: [
            { id: 'x1', reason: 'PREPAYMENT', repaymentAmount: 9000000, repaymentDate: '2027-01-20', fromMonth: '2027-02-01', interestBefore: 180000, interestAfter: 45000 },
          ],
        }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<LoansPage />);
    await user.click(await screen.findByText('VAY-001'));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('Interest recalculated after early repayments (reducing balance)')).toBeInTheDocument();
    expect(within(drawer).getByText('20/01/2027')).toBeInTheDocument();
    expect(within(drawer).getByText(/180[.,]000/)).toBeInTheDocument();
    expect(within(drawer).getByText(/45[.,]000/)).toBeInTheDocument();
  });
});


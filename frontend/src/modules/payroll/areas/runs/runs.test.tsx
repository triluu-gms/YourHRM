import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { Run, RunEmployee } from './api';
import { RunsPage } from './RunsPage';
import { RunDetailPage } from './RunDetailPage';
import { SimulationPage } from './SimulationPage';

const G1 = '018f0000-0000-7000-8000-0000000006a1';
const PER = '018f0000-0000-7000-8000-0000000006b1';
const R1 = '018f0000-0000-7000-8000-0000000006c1';
const E1 = '018f0000-0000-7000-8000-0000000006d1';
const year = new Date().getFullYear();

const run: Run = {
  id: R1,
  runNo: 'PR-2026-11-001',
  payGroupId: G1,
  payPeriodId: PER,
  legalEntityId: 'le',
  periodMonth: '2026-11-01',
  runType: 'REGULAR',
  subtypeCode: null,
  status: 'CALCULATED',
  calcMode: 'FINAL',
  calcPhase: 'DONE',
  calcSeq: 2,
  calcFinishedAt: '2026-11-28T03:00:00Z',
  chunksDone: 1,
  chunkCount: 1,
  paymentDate: '2026-12-05',
  stale: false,
  inputsChanged: true,
  approvalVersion: 0,
  unlockSeq: 0,
  totals: { headcount: 12, gross: 250000000, net: 198000000, pit: 9000000, siEmployee: 26250000, siEmployer: 53750000, employerCost: 303750000 },
  attendance: [],
  version: 4,
};

const employee: RunEmployee = {
  employmentId: E1,
  employeeNo: 'NV001',
  fullName: 'Nguyễn Văn A',
  chunkNo: 1,
  calcSeq: 2,
  status: 'OK',
  payBasis: 'GROSS',
  gross: 20000000,
  taxable: 19270000,
  siEmployee: 2100000,
  siEmployer: 4300000,
  pit: 800000,
  deductions: 0,
  net: 17100000,
  employerCost: 24300000,
};

const lookups = [
  http.get(`${API}/payroll/pay-groups`, () => HttpResponse.json([{ id: G1, code: 'VP_HN', nameVi: 'Văn phòng HN', legalEntityId: 'le', status: 'ACTIVE' }])),
  http.get(`${API}/payroll/pay-groups/${G1}/calendars`, () =>
    HttpResponse.json([
      {
        calendarYear: year,
        status: 'PUBLISHED',
        version: 1,
        periods: [{ id: PER, periodMonth: `${year}-11-01`, periodStart: `${year}-11-01`, periodEnd: `${year}-11-30`, payDate: `${year}-12-05`, status: 'OPEN' }],
      },
    ]),
  ),
  http.get(`${API}/payroll/components`, () => HttpResponse.json([])),
  http.get(`${API}/core/employee-categories`, () => HttpResponse.json([])),
  http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [{ employmentId: E1, employeeNo: 'NV001', fullName: 'Nguyễn Văn A' }], total: 1, page: 0, size: 20 })),
];

const detail = (r: Run) => [
  ...lookups,
  http.get(`${API}/payroll/runs/${R1}`, () => HttpResponse.json(r)),
  http.get(`${API}/payroll/runs/${R1}/employees`, () => HttpResponse.json([employee])),
];

async function pickOption(title: string, user: ReturnType<typeof userEvent.setup>) {
  const option = await waitFor(() => {
    const el = document.querySelector(`.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`);
    expect(el).not.toBeNull();
    return el as HTMLElement;
  });
  await user.click(option);
}

describe('RunsPage', () => {
  it('lists the runs and creates a regular run', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/runs`, () => HttpResponse.json([run])),
      http.post(`${API}/payroll/runs`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...run, id: 'new', status: 'DRAFT' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RunsPage />);
    expect(await screen.findByText('PR-2026-11-001')).toBeInTheDocument();
    expect(screen.getByText('11/2026')).toBeInTheDocument();
    expect(screen.getByText('Calculated')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /New run/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText('Pay group'));
    await pickOption('VP_HN – Văn phòng HN', user);
    await user.click(within(drawer).getByLabelText('Pay period'));
    await pickOption(`11/${year} (01/11/${year} – 30/11/${year})`, user);
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toEqual({
        payGroupId: G1,
        payPeriodId: PER,
        runType: 'REGULAR',
        subtypeCode: null,
        pitMonthMode: null,
        finalSettlementId: null,
        population: null,
        components: null,
      }),
    );
  });
});

describe('RunDetailPage', () => {
  it('shows the totals and warnings of a calculated run and submits it', async () => {
    let submitted = false;
    server.use(
      ...detail(run),
      http.post(`${API}/payroll/runs/${R1}/submit`, () => {
        submitted = true;
        return HttpResponse.json({ ...run, status: 'SUBMITTED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RunDetailPage runId={R1} />);
    expect(await screen.findByText('Run PR-2026-11-001')).toBeInTheDocument();
    expect(screen.getByText(/Variable inputs changed after the calculation/)).toBeInTheDocument();
    expect(screen.getByText(/198[.,]000[.,]000/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Keep inputs for later' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Delete' })).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Submit for approval/ }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(submitted).toBe(true));
  });

  it('reports blocking exceptions when the submit is refused', async () => {
    server.use(...detail(run), http.post(`${API}/payroll/runs/${R1}/submit`, () => problem(409, 'run-has-blocking-exceptions')));
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RunDetailPage runId={R1} />);
    await user.click(await screen.findByRole('button', { name: /Submit for approval/ }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText(/Blocking exceptions prevent the submit/)).toBeInTheDocument();
  });

  it('calculates and deletes a draft run that was never approved', async () => {
    let calculated = false;
    const draft: Run = { ...run, status: 'DRAFT', calcSeq: 0, calcPhase: 'NONE', inputsChanged: false, totals: null };
    server.use(
      ...detail(draft),
      http.post(`${API}/payroll/runs/${R1}/calculate`, () => {
        calculated = true;
        return HttpResponse.json({ ...draft, calcPhase: 'DONE', status: 'CALCULATED', calcSeq: 1 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RunDetailPage runId={R1} />);
    expect(await screen.findByText('Not calculated yet.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Delete' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Submit for approval/ })).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Calculate/ }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(calculated).toBe(true));
  });

  it('cancels a run with a required reason', async () => {
    let body: unknown;
    server.use(
      ...detail(run),
      http.post(`${API}/payroll/runs/${R1}/cancel`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...run, status: 'CANCELLED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RunDetailPage runId={R1} />);
    await user.click(await screen.findByRole('button', { name: 'Cancel run' }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    expect(await within(modal).findByText('Enter a reason.')).toBeInTheDocument();
    await user.type(within(modal).getByLabelText('Reason'), 'Sai kỳ');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Sai kỳ' }));
  });

  it('opens an employee result with its pay lines', async () => {
    server.use(
      ...detail(run),
      http.get(`${API}/payroll/runs/${R1}/employees/${E1}`, () =>
        HttpResponse.json({
          employee,
          lines: [
            { componentCode: 'BASE', componentName: 'Lương cơ bản', lineSeq: 1, amount: 20000000, quantity: 26, rate: null },
            { componentCode: 'HI_EE', componentName: 'HI_EE', kind: 'EMPLOYEE_CONTRIBUTION', lineSeq: 2, amount: 675000, quantity: 45000000, rate: 1.5 },
            { componentCode: 'UNPAID_DEDUCTION', componentName: 'Nghỉ không lương', kind: 'INFORMATION', lineSeq: 3, amount: 1304348, quantity: 1, rate: 1304347.826087 },
          ],
          contributions: [{ type: 'BHXH', basis: 20000000, employee: 1600000, employer: 3500000, status: 'CONTRIBUTING' }],
          sources: {},
        }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RunDetailPage runId={R1} />);
    await user.click(await screen.findByRole('button', { name: 'NV001' }));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('Lương cơ bản')).toBeInTheDocument();
    expect(within(drawer).getByText('BHXH')).toBeInTheDocument();
    // FE-BUG-004: a percentage keeps its decimals, a unit price stays money; FE-BUG-030: information line marked
    expect(within(drawer).getByText(/^1,5\s%$/)).toBeInTheDocument();
    expect(within(drawer).getAllByText('1.304.348').length).toBeGreaterThanOrEqual(2);
    expect(within(drawer).getByText('Info only, not added')).toBeInTheDocument();
    // FE-BUG-032: a money-valued quantity (the SI basis) is grouped like the payslip
    expect(within(drawer).getByText('45.000.000')).toBeInTheDocument();
    expect(within(drawer).queryByText('45000000')).not.toBeInTheDocument();
  });

  it('shows run exceptions in the UI language with the BLOCK / WARN levels (FE-BUG-010)', async () => {
    server.use(
      ...detail(run),
      http.get(`${API}/payroll/runs/${R1}/exceptions`, () =>
        HttpResponse.json({
          runId: R1,
          status: 'CALCULATED',
          blocking: true,
          run: [{ code: 'INPUTS_CHANGED', severity: 'BLOCK', message: 'Inputs changed' }],
          employees: [
            { employmentId: E1, employeeNo: 'NV001', fullName: 'An', code: 'BANK_MISSING', severity: 'WARN', message: 'No bank account is known for the employee' },
            { employmentId: E1, employeeNo: 'NV001', fullName: 'An', code: 'NET_BELOW_PCT', severity: 'WARN', message: 'The net pay is below 60% of the gross' },
          ],
          byCode: { BANK_MISSING: 1, NET_BELOW_PCT: 1, INPUTS_CHANGED: 1 },
        }),
      ),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<RunDetailPage runId={R1} />);
    await user.click(await screen.findByRole('tab', { name: 'Ngoại lệ' }));
    expect(await screen.findByText('Nhân viên chưa có tài khoản ngân hàng nhận lương còn hiệu lực.')).toBeInTheDocument();
    expect(screen.getByText('Thực lĩnh thấp hơn 60% tổng thu nhập.')).toBeInTheDocument();
    expect(screen.queryByText(/No bank account/)).not.toBeInTheDocument();
    expect(screen.getAllByText('Cảnh báo').length).toBe(2);
    expect(screen.getByText('Chặn')).toBeInTheDocument();
  });

  it('offers only the pay and unlock actions on an approved run, per permission', async () => {
    server.use(
      ...detail({ ...run, status: 'APPROVED', approvedAt: '2026-11-29T03:00:00Z', inputsChanged: false }),
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.RUN_VIEW, P.RUN_PAY))),
    );
    await changeLanguage('en');
    renderPage(<RunDetailPage runId={R1} />);
    expect(await screen.findByRole('button', { name: 'Mark as paid' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Request unlock' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cancel run' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Recalculate/ })).not.toBeInTheDocument();
  });

  it('exports the payroll register and the variance report with a threshold (US-PAY-035)', async () => {
    const asked: URL[] = [];
    const createObjectURL = URL.createObjectURL;
    const revokeObjectURL = URL.revokeObjectURL;
    URL.createObjectURL = () => 'blob:register';
    URL.revokeObjectURL = () => undefined;
    const xlsx = ({ request }: { request: Request }) => {
      asked.push(new URL(request.url));
      return new HttpResponse(new Uint8Array([80, 75, 3, 4]), {
        headers: { 'Content-Type': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' },
      });
    };
    try {
      server.use(
        ...detail({ ...run, status: 'APPROVED', approvedAt: '2026-11-29T03:00:00Z', inputsChanged: false }),
        http.get(`${API}/payroll/runs/${R1}/register/xlsx`, xlsx),
        http.get(`${API}/payroll/runs/${R1}/variance/xlsx`, xlsx),
      );
      await changeLanguage('en');
      const user = userEvent.setup();
      renderPage(<RunDetailPage runId={R1} />);
      await user.click(await screen.findByRole('button', { name: /Export Excel/ }));
      await user.click(await screen.findByText('Payroll register (signature block, summaries)'));
      await waitFor(() => expect(asked.map((u) => u.pathname)).toEqual([`/api/v1/payroll/runs/${R1}/register/xlsx`]));
      expect(asked[0]?.searchParams.get('lang')).toBe('en');

      await user.click(screen.getByRole('button', { name: /Export Excel/ }));
      await user.click(await screen.findByText('Variance report vs the previous run'));
      const modal = await screen.findByRole('dialog');
      await user.type(within(modal).getByLabelText('Highlight threshold'), '15');
      await user.click(within(modal).getByRole('button', { name: 'Download' }));
      await waitFor(() => expect(asked).toHaveLength(2));
      expect(asked[1]?.pathname).toBe(`/api/v1/payroll/runs/${R1}/variance/xlsx`);
      expect(asked[1]?.searchParams.get('thresholdPct')).toBe('15');
    } finally {
      URL.createObjectURL = createObjectURL;
      URL.revokeObjectURL = revokeObjectURL;
    }
  }, 30_000);

  it('offers no export when the amounts are masked', async () => {
    server.use(...detail({ ...run, totals: { headcount: 12, gross: null, net: null } }));
    await changeLanguage('en');
    renderPage(<RunDetailPage runId={R1} />);
    expect(await screen.findByText('Run PR-2026-11-001')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Export Excel/ })).not.toBeInTheDocument();
  });
});

describe('SimulationPage', () => {
  it('simulates a payslip and shows the net', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.post(`${API}/payroll/simulations`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({
          employmentId: E1,
          employeeNo: 'NV001',
          fullName: 'Nguyễn Văn A',
          period: { id: PER, payGroupId: G1, periodMonth: `${year}-11-01`, periodStart: `${year}-11-01`, periodEnd: `${year}-11-30`, stdDayMethod: 'FIXED_DAYS' },
          stdDays: 26,
          result: {
            segments: [],
            lines: [
              { code: 'BASE', name: 'Lương cơ bản', amount: 20000000 },
              { code: 'SI_EE', name: 'BHXH người lao động', kind: 'EMPLOYEE_CONTRIBUTION', quantity: 4960000, rate: 8, amount: 396800 },
              { code: 'PIT', name: 'Thuế TNCN', kind: 'TAX', quantity: 34733200, amount: 800000 },
            ],
            totals: { gross: 20000000, employeeInsurance: 2100000, pit: 800000, net: 17123456 },
            contributions: [{ type: 'HI', status: 'CONTRIBUTE', basis: 4960000, eeRatePct: 1.5, erRatePct: 3, employee: 74400, employer: 148800 }],
            exceptions: [],
            pit: null,
          },
          prior: { taxMonth: `${year}-12-01`, asAdditionalPayment: true, taxableIncome: 62000000, employeeInsurance: 5566800, pitWithheld: 2650800, runs: 1 },
        });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<SimulationPage />);
    await user.click(await screen.findByLabelText('Employee'));
    await pickOption('NV001 – Nguyễn Văn A', user);
    await user.click(screen.getByLabelText('Pay group'));
    await pickOption('VP_HN – Văn phòng HN', user);
    await user.click(screen.getByLabelText('Pay period'));
    await pickOption(`11/${year} (01/11/${year} – 30/11/${year})`, user);
    await user.click(screen.getByLabelText('Ignore the timesheet'));
    await user.click(screen.getByLabelText('Simulate as an additional payment of the tax month'));
    await user.click(screen.getByRole('button', { name: /Simulate/ }));
    await waitFor(() =>
      expect(body).toMatchObject({ employmentId: E1, payPeriodId: PER, ignoreTimesheet: true, asAdditionalPayment: true, salary: null, attendance: [], inputs: [] }),
    );
    expect(await screen.findByText(/17[.,]123[.,]456/)).toBeInTheDocument();
    // FE-BUG-032: money-valued quantities are formatted; FE-BUG-035: rates keep their decimals
    expect(screen.getAllByText('4.960.000').length).toBeGreaterThanOrEqual(2); // line quantity and contribution basis
    expect(screen.getByText('34.733.200')).toBeInTheDocument();
    expect(screen.getByText('1,5 % / 3 %')).toBeInTheDocument();
    // FE-BUG-024: what the earlier payments of the tax month brought in is shown apart
    const prior = screen.getByTestId('sim-prior');
    expect(prior).toHaveTextContent('Already paid in the tax month');
    expect(prior).toHaveTextContent(`12/${year}`);
    expect(prior).toHaveTextContent('2.650.800');
  });
});

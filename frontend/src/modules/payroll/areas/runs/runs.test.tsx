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
          lines: [{ componentCode: 'BASE', componentName: 'Lương cơ bản', lineSeq: 1, amount: 20000000, quantity: 26, rate: null }],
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
            lines: [{ code: 'BASE', name: 'Lương cơ bản', amount: 20000000 }],
            totals: { gross: 20000000, employeeInsurance: 2100000, pit: 800000, net: 17123456 },
            contributions: [],
            exceptions: [],
            pit: null,
          },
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
    await user.click(screen.getByRole('button', { name: /Simulate/ }));
    await waitFor(() => expect(body).toMatchObject({ employmentId: E1, payPeriodId: PER, ignoreTimesheet: true, salary: null, attendance: [], inputs: [] }));
    expect(await screen.findByText(/17[.,]123[.,]456/)).toBeInTheDocument();
  });
});

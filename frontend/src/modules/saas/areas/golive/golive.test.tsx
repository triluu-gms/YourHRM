import { describe, expect, it, beforeEach } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { USER_ID } from '@/test/fixtures';
import { meSaas } from './testSupport';
import { changeLanguage } from '@/shared/i18n';
import type { Me } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import type { BatchView, ComparisonView, Dashboard, PlanView, Report, RunView, TemplateView } from './api';
import { GoLivePlansPage } from './GoLivePlansPage';
import { GoLivePlanPage } from './GoLivePlanPage';
import { parseTotalsCsv } from './ControlTotalsTab';

const LE = '018f0000-0000-7000-8000-0000000009a1';
const PLAN = '018f0000-0000-7000-8000-00000000a001';
const JOB = '018f0000-0000-7000-8000-00000000b001';
const RUN = '018f0000-0000-7000-8000-00000000c001';
const PAYRUN = '018f0000-0000-7000-8000-00000000d001';
const OTHER = '018f0000-0000-7000-8000-00000000e001';

const ALL = Object.values(P);
const asMe = (me: Me) => http.get(`${API}/core/me`, () => HttpResponse.json(me));

const lookups = [http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { shortName: 'Cty A' } }]))];

const plan = (extra: Partial<PlanView> = {}): PlanView => ({
  id: PLAN,
  legalEntityId: LE,
  legalEntityCode: 'LE01',
  goLiveMonth: '2027-04-01',
  cutoffDate: '2027-03-31',
  taxYearStart: '2027-01-01',
  taxYear: 2027,
  status: 'OPEN',
  skippedSteps: ['LOAN'],
  comparisonTolerance: 0,
  note: null,
  signedOff: false,
  ...extra,
});

const job = { jobId: JOB, importType: 'OB_YTD_PAYROLL', mode: 'OPENING_BALANCE', status: 'VALIDATED', rowCount: 10, errorCount: 0, warningCount: 0, unmappedColumns: 1, mismatches: 0, waivers: 0, createdAt: '2027-03-02T01:00:00Z' };

const dashboard = (p: PlanView = plan()): Dashboard => ({
  plan: p,
  steps: [
    { step: 'ORG', stepNo: 1, nameVi: 'Cơ cấu tổ chức', nameEn: 'Org units', required: true, skippable: false, status: 'DONE', mayLoad: true, importTypes: [{ importType: 'CORE_ORG_UNIT', registered: true, latestJob: null }] },
    { step: 'YTD_PAYROLL', stepNo: 5, nameVi: 'Lũy kế', nameEn: 'Year to date', required: true, skippable: false, status: 'IN_PROGRESS', mayLoad: true, importTypes: [{ importType: 'OB_YTD_PAYROLL', registered: true, latestJob: job }] },
  ],
  blockers: [
    { code: 'UNMAPPED_COLUMNS', subject: 'OB_YTD_PAYROLL', messageVi: '1 cột', messageEn: '1 column(s) outside the template not mapped', details: [JOB] },
    { code: 'MISSING_MONTHS', subject: 'NV001', messageVi: 'Thiếu', messageEn: 'Year-to-date months missing: 2027-02', details: ['2027-02-01'] },
  ],
  checklist: [
    { code: 'PLAN', labelVi: 'Đã chốt tháng', labelEn: 'Go-live month agreed', done: true },
    { code: 'SIGNED_OFF', labelVi: 'Đã ký', labelEn: 'Reconciliation signed by HR/C&B and finance', done: false },
  ],
  readyForSignOff: false,
});

const planHandlers = (d: Dashboard) => [
  ...lookups,
  http.get(`${API}/saas/golive/plans/${PLAN}/dashboard`, () => HttpResponse.json(d)),
];

beforeEach(async () => {
  server.use(asMe(meSaas(...ALL)));
  await changeLanguage('en');
});

async function pickOption(title: string, user: ReturnType<typeof userEvent.setup>) {
  const option = await waitFor(() => {
    const el = document.querySelector(`.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`);
    expect(el).not.toBeNull();
    return el as HTMLElement;
  });
  await user.click(option);
}

describe('GoLivePlansPage', () => {
  const catalogue: TemplateView[] = [
    { step: 'ORG', stepNo: 1, stepNameVi: 'Cơ cấu', stepNameEn: 'Org units, positions, cost centres', importType: 'CORE_ORG_UNIT', anchor: true, registered: true, ownerModule: 'core', nameVi: 'Đơn vị', nameEn: 'Org units', templateVersion: '1', dependsOn: [], controlChecks: [], latestJob: null },
    { step: 'COMPARISON', stepNo: 0, stepNameVi: 'So sánh', stepNameEn: 'Payroll comparison (optional)', importType: 'PAY_LEGACY_PAYROLL', anchor: true, registered: false, dependsOn: [], controlChecks: [] },
  ];

  it('lists the plans and the template catalogue in load order, and creates a plan', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/saas/golive/plans`, () => HttpResponse.json([plan({ status: 'LOCKED', lockedByRunNo: 'PR-0001', lockedPeriodMonth: '2027-04-01', signedOff: true })])),
      http.get(`${API}/saas/golive/catalogue`, () => HttpResponse.json(catalogue)),
      http.post(`${API}/saas/golive/plans`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(plan(), { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<GoLivePlansPage />);
    expect(await screen.findByText('LE01 – Cty A')).toBeInTheDocument();
    expect(screen.getByText('Locked')).toBeInTheDocument();
    expect(screen.getByText('Run PR-0001 of 04/2027')).toBeInTheDocument();

    await user.click(screen.getByRole('tab', { name: 'Template catalogue' }));
    expect(await screen.findByText('1. Org units, positions, cost centres')).toBeInTheDocument();
    expect(screen.getByText('Not available')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Load/ })).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /New plan/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('combobox', { name: 'Legal entity' }));
    await pickOption('LE01 – Cty A', user);
    const month = within(drawer).getByPlaceholderText(/Select month/);
    await user.click(month);
    await user.type(month, '04/2027{Enter}');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toMatchObject({ legalEntityId: LE, goLiveMonth: '2027-04-01', comparisonTolerance: 0 }));
  });

  it('hides plan creation without the update permission', async () => {
    server.use(asMe(meSaas(P.GOLIVE_VIEW)), ...lookups, http.get(`${API}/saas/golive/plans`, () => HttpResponse.json([])));
    renderPage(<GoLivePlansPage />);
    expect(await screen.findByText('No legal entity has a go-live plan yet.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New plan/ })).not.toBeInTheDocument();
  });
});

describe('GoLivePlanPage overview', () => {
  it('shows the cut-over plan, checklist, steps and blockers with the missing months from Payroll', async () => {
    server.use(...planHandlers(dashboard()));
    renderPage(<GoLivePlanPage planId={PLAN} />);
    expect(await screen.findByText('Go-live month 04/2027, balances as at 31/03/2027')).toBeInTheDocument();
    expect(screen.getByText(/Open: load the templates/)).toBeInTheDocument();
    expect(screen.getByText('Go-live month agreed')).toBeInTheDocument();
    expect(screen.getByText('Missing year-to-date months')).toBeInTheDocument();
    expect(screen.getByText('02/2027')).toBeInTheDocument();
    expect(screen.getByText(/Payroll reports pre-go-live months/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Edit plan/ })).toBeInTheDocument();
  });

  it('shows the lock and hides editing on a locked plan', async () => {
    server.use(...planHandlers(dashboard(plan({ status: 'LOCKED', lockedAt: '2027-05-05T03:00:00Z', lockedByRunNo: 'PR-0001', lockedPeriodMonth: '2027-04-01' }))));
    renderPage(<GoLivePlanPage planId={PLAN} />);
    expect(await screen.findByText(/by the approval of run PR-0001 \(04\/2027\)/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Edit plan/ })).not.toBeInTheDocument();
  });
});

describe('Unknown-column mapping', () => {
  it('maps an unknown column to a template field through Core', async () => {
    let body: unknown;
    server.use(
      ...planHandlers(dashboard()),
      http.get(`${API}/core/imports/types`, () =>
        HttpResponse.json([{ code: 'OB_YTD_PAYROLL', nameVi: 'Lũy kế', nameEn: 'YTD', columns: [{ key: 'GROSS', headerVi: 'Tổng thu nhập', headerEn: 'Gross income', required: true }] }]),
      ),
      http.get(`${API}/core/imports/jobs/${JOB}`, () =>
        HttpResponse.json({ id: JOB, importType: 'OB_YTD_PAYROLL', mode: 'OPENING_BALANCE', status: 'VALIDATED', rowCount: 10, errorCount: 0, columnMappings: [{ index: 7, header: 'Thu nhập khác', target: null }] }),
      ),
      http.post(`${API}/core/imports/jobs/${JOB}/column-mappings`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ id: JOB, importType: 'OB_YTD_PAYROLL', mode: 'OPENING_BALANCE', status: 'VALIDATING', rowCount: 10, errorCount: 0, columnMappings: [{ index: 7, header: 'Thu nhập khác', target: 'DOCUMENT' }] });
      }),
    );
    const user = userEvent.setup();
    renderPage(<GoLivePlanPage planId={PLAN} initialTab="columns" />);
    expect(await screen.findByText('Thu nhập khác')).toBeInTheDocument();
    expect(screen.getAllByText('Not mapped').length).toBeGreaterThan(0);
    await user.click(screen.getByRole('combobox', { name: 'Target of Thu nhập khác' }));
    await pickOption('Keep as a document (not loaded)', user);
    await user.click(screen.getByRole('button', { name: /Save mapping/ }));
    await waitFor(() => expect(body).toEqual([{ index: 7, header: 'Thu nhập khác', target: 'DOCUMENT' }]));
    expect(await screen.findByText('Mapped')).toBeInTheDocument();
  });
});

describe('Control totals', () => {
  it('parses the CSV upload', () => {
    expect(parseTotalsCsv('source,metric,grain_key,value\nLEGACY_PAYROLL,gross_total,ALL,1000\nVSS_C12;SI_EE;2027-03;50')).toEqual({
      totals: [
        { source: 'LEGACY_PAYROLL', metric: 'GROSS_TOTAL', grainKey: 'ALL', value: 1000 },
        { source: 'VSS_C12', metric: 'SI_EE', grainKey: '2027-03', value: 50 },
      ],
      badLines: [],
    });
    expect(parseTotalsCsv('BAD,X,ALL,1\nOTHER,OK_CODE,,abc').badLines).toEqual([1, 2]);
  });

  it('adds a control total and hides entry without the permission', async () => {
    let body: unknown;
    server.use(
      ...planHandlers(dashboard()),
      http.get(`${API}/saas/golive/plans/${PLAN}/control-totals`, () =>
        HttpResponse.json([{ id: 't1', source: 'LEGACY_PAYROLL', metric: 'GROSS_TOTAL', grainKey: 'ALL', value: 125000000 }]),
      ),
      http.put(`${API}/saas/golive/plans/${PLAN}/control-totals`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json([]);
      }),
    );
    const user = userEvent.setup();
    const { unmount } = renderPage(<GoLivePlanPage planId={PLAN} initialTab="totals" />);
    expect(await screen.findByText('GROSS_TOTAL')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Add total/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText(/Metric/), 'si_ee');
    await user.type(within(drawer).getByLabelText('Value'), '8000000');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual([{ source: 'LEGACY_PAYROLL', metric: 'SI_EE', grainKey: 'ALL', value: 8000000 }]));
    unmount();

    server.use(asMe(meSaas(P.GOLIVE_VIEW)));
    renderPage(<GoLivePlanPage planId={PLAN} initialTab="totals" />);
    expect(await screen.findByText('GROSS_TOTAL')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Add total/ })).not.toBeInTheDocument();
  });
});

describe('Reconciliation and sign-off', () => {
  const report: Report = {
    plan: plan(),
    lines: [
      { key: 'CONTROL:GROSS_TOTAL', source: 'CUSTOMER_TOTAL', checkCode: 'GROSS_TOTAL', grainKey: 'ALL', controlValue: 1000, importedValue: 900, difference: -100, tolerance: 0, status: 'UNEXPLAINED' },
    ],
    differenceCount: 1,
    unexplainedCount: 1,
    blockers: [],
    sha256: 'abcdef0123456789abcd',
  };
  const run = (extra: Partial<RunView> = {}): RunView => ({
    id: RUN,
    runNo: 2,
    status: 'PENDING',
    linesSha256: 'x',
    lineCount: 1,
    differenceCount: 1,
    unexplainedCount: 0,
    blockerCount: 0,
    createdAt: '2027-03-20T01:00:00Z',
    ...extra,
  });

  it('explains a difference and signs the frozen run as HR', async () => {
    let note: unknown;
    let sign: unknown;
    server.use(
      ...planHandlers(dashboard()),
      http.get(`${API}/saas/golive/plans/${PLAN}/reconciliation`, () => HttpResponse.json(report)),
      http.post(`${API}/saas/golive/plans/${PLAN}/reconciliation/explanations`, async ({ request }) => {
        note = await request.json();
        return HttpResponse.json({ ...report, unexplainedCount: 0, lines: [{ ...report.lines[0], status: 'EXPLAINED', explanation: 'Bonus paid outside' }] });
      }),
      http.get(`${API}/saas/golive/plans/${PLAN}/reconciliation-runs`, () => HttpResponse.json([run({ financeSignedBy: OTHER, financeSignedAt: '2027-03-21T01:00:00Z' })])),
      http.post(`${API}/saas/golive/plans/${PLAN}/reconciliation-runs/${RUN}/sign`, async ({ request }) => {
        sign = await request.json();
        return HttpResponse.json(run({ status: 'SIGNED', hrSignedBy: USER_ID }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<GoLivePlanPage planId={PLAN} initialTab="reconciliation" />);
    expect(await screen.findByText('GROSS_TOTAL')).toBeInTheDocument();
    expect(screen.getByText('Unexplained', { selector: '.ant-tag' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Explain/ }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Explanation'), 'Bonus paid outside');
    await user.click(within(modal).getByRole('button', { name: 'Explain' }));
    await waitFor(() => expect(note).toEqual({ key: 'CONTROL:GROSS_TOTAL', grainKey: 'ALL', explanation: 'Bonus paid outside' }));
    expect(await screen.findByText('Bonus paid outside')).toBeInTheDocument();

    await user.click(await screen.findByRole('button', { name: /Sign as HR\/C&B/ }));
    const confirm = await screen.findByRole('dialog', { name: /Sign run #2/ });
    await user.click(within(confirm).getByRole('button', { name: 'Sign' }));
    await waitFor(() => expect(sign).toEqual({ role: 'HR' }));
  });

  it('blocks the second signature by the same person and hides signing without the permission', async () => {
    server.use(
      ...planHandlers(dashboard()),
      http.get(`${API}/saas/golive/plans/${PLAN}/reconciliation`, () => HttpResponse.json(report)),
      http.get(`${API}/saas/golive/plans/${PLAN}/reconciliation-runs`, () => HttpResponse.json([run({ hrSignedBy: USER_ID, hrSignedAt: '2027-03-21T01:00:00Z' })])),
    );
    const { unmount } = renderPage(<GoLivePlanPage planId={PLAN} initialTab="reconciliation" />);
    expect(await screen.findByRole('button', { name: /Sign as Finance/ })).toBeDisabled();
    unmount();
    server.use(asMe(meSaas(P.GOLIVE_VIEW)));
    renderPage(<GoLivePlanPage planId={PLAN} initialTab="reconciliation" />);
    expect(await screen.findByText('#2')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Sign as/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Freeze the report/ })).not.toBeInTheDocument();
  });
});

describe('Adjustment batches', () => {
  const batch = (extra: Partial<BatchView> = {}): BatchView => ({
    id: 'b1',
    batchNo: 'ADJ-0001',
    legalEntityId: LE,
    reason: 'Wrong YTD gross for NV001',
    status: 'SUBMITTED',
    requestedBy: OTHER,
    createdAt: '2027-05-06T01:00:00Z',
    lines: [{ lineNo: 1, ledger: 'YTD', employeeNo: 'NV001', month: '2027-02-01', code: 'GROSS', delta: 500000 }],
    ...extra,
  });
  const locked = plan({ status: 'LOCKED', lockedAt: '2027-05-05T03:00:00Z', lockedByRunNo: 'PR-0001', lockedPeriodMonth: '2027-04-01' });

  it('approves a batch requested by someone else', async () => {
    let body: unknown;
    server.use(
      ...planHandlers(dashboard(locked)),
      http.get(`${API}/saas/golive/plans/${PLAN}/adjustments`, () => HttpResponse.json([batch(), batch({ id: 'b2', batchNo: 'ADJ-0002', requestedBy: USER_ID })])),
      http.get(`${API}/saas/golive/plans/${PLAN}/adjustments/b1`, () => HttpResponse.json(batch())),
      http.post(`${API}/saas/golive/plans/${PLAN}/adjustments/b1/decision`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(batch({ status: 'APPROVED' }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<GoLivePlanPage planId={PLAN} initialTab="adjustments" />);
    expect(await screen.findByText('ADJ-0001')).toBeInTheDocument();
    const decide = screen.getAllByRole('button', { name: /Decide/ });
    expect(decide[1]).toBeDisabled();
    await user.click(decide[0]!);
    const modal = await screen.findByRole('dialog');
    expect(await within(modal).findByText('NV001')).toBeInTheDocument();
    await user.click(within(modal).getByRole('button', { name: 'Decide' }));
    await waitFor(() => expect(body).toEqual({ approve: true, note: null }));
  });

  it('hides the request and the decision without the permissions', async () => {
    server.use(asMe(meSaas(P.GOLIVE_VIEW)), ...planHandlers(dashboard(locked)), http.get(`${API}/saas/golive/plans/${PLAN}/adjustments`, () => HttpResponse.json([batch()])));
    renderPage(<GoLivePlanPage planId={PLAN} initialTab="adjustments" />);
    expect(await screen.findByText('ADJ-0001')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New adjustment batch/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Decide/ })).not.toBeInTheDocument();
  });
});

describe('Legacy payroll comparison', () => {
  const view: ComparisonView = {
    planId: PLAN,
    runId: PAYRUN,
    runNo: 'PR-CMP-1',
    runStatus: 'CALCULATED',
    periodMonth: '2027-03',
    tolerance: 0,
    employeeCount: 1,
    differenceCount: 1,
    unmappedCount: 1,
    notedCount: 0,
    rows: [
      { employeeNo: 'NV001', fullName: 'Nguyễn Văn A', elementCode: 'BASE_SALARY', legacyCodes: 'LUONG_CB', legacyAmount: 10000000, yourhrmAmount: 10050000, difference: 50000, status: 'DIFFERENT' },
      { employeeNo: 'NV001', fullName: 'Nguyễn Văn A', elementCode: null, legacyCodes: 'PC_XANG', legacyAmount: 300000, status: 'UNMAPPED' },
    ],
  };

  it('compares per employee and element and adds a note', async () => {
    let body: unknown;
    server.use(
      ...planHandlers(dashboard()),
      http.get(`${API}/payroll/runs`, () => HttpResponse.json([{ id: PAYRUN, runNo: 'PR-CMP-1', legalEntityId: LE, periodMonth: '2027-03-01', runType: 'COMPARISON', status: 'CALCULATED' }])),
      http.get(`${API}/saas/golive/plans/${PLAN}/comparison/${PAYRUN}`, () => HttpResponse.json(view)),
      http.post(`${API}/saas/golive/plans/${PLAN}/comparison/${PAYRUN}/notes`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...view, notedCount: 1, rows: [{ ...view.rows[0], note: 'Rounding' }, view.rows[1]] });
      }),
    );
    const user = userEvent.setup();
    renderPage(<GoLivePlanPage planId={PLAN} initialTab="comparison" />);
    expect(await screen.findByText('LUONG_CB')).toBeInTheDocument();
    expect(screen.getByText('Different')).toBeInTheDocument();
    expect(screen.getByText(/1 legacy item has no payroll element/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Export CSV/ })).toBeInTheDocument();
    const notes = screen.getAllByRole('button', { name: 'Note' });
    expect(notes).toHaveLength(1);
    await user.click(notes[0]!);
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByRole('textbox'), 'Rounding');
    await user.click(within(modal).getByRole('button', { name: 'Note' }));
    await waitFor(() => expect(body).toEqual({ employeeNo: 'NV001', elementCode: 'BASE_SALARY', note: 'Rounding' }));
    expect(await screen.findByText('Rounding')).toBeInTheDocument();
  });

  it('hides notes without the update permission', async () => {
    server.use(
      asMe(meSaas(P.GOLIVE_VIEW)),
      ...planHandlers(dashboard()),
      http.get(`${API}/payroll/runs`, () => HttpResponse.json([{ id: PAYRUN, runNo: 'PR-CMP-1', legalEntityId: LE, periodMonth: '2027-03-01', runType: 'COMPARISON', status: 'CALCULATED' }])),
      http.get(`${API}/saas/golive/plans/${PLAN}/comparison/${PAYRUN}`, () => HttpResponse.json(view)),
    );
    renderPage(<GoLivePlanPage planId={PLAN} initialTab="comparison" />);
    expect(await screen.findByText('LUONG_CB')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Note' })).not.toBeInTheDocument();
  });
});

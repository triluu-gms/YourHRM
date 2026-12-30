import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { AllocRule, ApplyResult, RunAllocation } from './api';
import { CostAllocationPage } from './CostAllocationPage';
import { StarterTemplatePage } from './StarterTemplatePage';
import { CostEstimatePage } from './CostEstimatePage';
import { FxPoliciesPage } from './RulesPages';

const LE = '018f0000-0000-7000-8000-0000000007a1';
const CC1 = '018f0000-0000-7000-8000-0000000007c1';
const R1 = '018f0000-0000-7000-8000-0000000007d1';
const E1 = '018f0000-0000-7000-8000-0000000007e1';

const lookups = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { shortName: 'Cty A' } }])),
  http.get(`${API}/core/cost-centres`, () => HttpResponse.json([{ id: CC1, code: 'CC1', name: 'Sản xuất' }])),
];

describe('CostAllocationPage (BR-PAY-114)', () => {
  it('lists the rules and allocates an approved run', async () => {
    const rule: AllocRule = {
      id: 'r1', legalEntityId: LE, employmentId: E1, basis: 'PERCENT', splits: [{ costCentreId: CC1, projectCode: null, pct: 100 }],
      validFrom: '2027-01-01', validTo: null, note: null, version: 0,
    };
    const allocation: RunAllocation = {
      runId: R1, periodMonth: '2027-01-01', employees: 1, totalCost: 24700000, allocated: 24700000,
      items: [{ employmentId: E1, cost: 24700000, shares: [{ costCentreId: CC1, projectCode: null, basis: 'PERCENT', pct: 100, amount: 24700000 }], note: null }],
    };
    let allocated = false;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/cost-allocation-rules`, () => HttpResponse.json([rule])),
      http.get(`${API}/payroll/runs`, () => HttpResponse.json([{ id: R1, runNo: 'RUN-202701-1', status: 'APPROVED' }])),
      http.get(`${API}/payroll/runs/${R1}/cost-allocation`, () => HttpResponse.json(allocated ? allocation : { ...allocation, allocated: 0, items: [] })),
      http.post(`${API}/payroll/runs/${R1}/cost-allocation`, () => {
        allocated = true;
        return HttpResponse.json(allocation);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CostAllocationPage />);
    expect(await screen.findByText('By percent')).toBeInTheDocument();
    expect(screen.getByText('One employee')).toBeInTheDocument();
    await user.click(screen.getByRole('tab', { name: 'Run allocation' }));
    await user.click(await screen.findByRole('combobox', { name: 'Payroll run' }));
    await user.click(await screen.findByTitle('RUN-202701-1 (APPROVED)'));
    await user.click(screen.getByRole('button', { name: 'Allocate' }));
    await waitFor(() => expect(allocated).toBe(true));
    await waitFor(() => expect(screen.getByTestId('allocated-total').textContent).toMatch(/24[.,]700[.,]000/));
  });
});

describe('Project hours by ERP project code (PAY-P2-07)', () => {
  it('shows project codes, offers the Excel import and checks the code', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/payroll/cost-allocation-rules`, () => HttpResponse.json([])),
      http.get(`${API}/payroll/cost-allocation-hours`, () =>
        HttpResponse.json([{ id: 'h1', employmentId: E1, periodMonth: '2027-01-01', costCentreId: null, projectCode: 'PRJ-001', hours: 30, source: 'IMPORT' }]),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CostAllocationPage />);
    await user.click(await screen.findByRole('tab', { name: 'Project hours' }));
    expect(await screen.findByText('PRJ-001')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Import Excel/ })).toBeInTheDocument();
    await user.type(screen.getByLabelText('Project code (ERP)'), 'PRJ;01');
    await user.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText(/Project code: letters, digits/)).toBeInTheDocument();
  });
});

describe('StarterTemplatePage (BR-PAY-011)', () => {
  it('applies the template and shows what was created', async () => {
    let body: Record<string, unknown> | undefined;
    const result: ApplyResult = {
      id: 'a1', templateCode: 'VN_STANDARD', templateVersion: '2027.1', validFrom: '2027-01-01', legalEntityId: null, chartOfAccounts: null,
      components: { created: ['ALW_LUNCH', 'BONUS_KPI'], existing: [] }, structures: { created: ['VN_OFFICE'], existing: ['VN_FACTORY'] },
      glMappings: { created: [], existing: [] }, warnings: ['No legal entity given: GL mappings not created'],
    };
    server.use(
      ...lookups,
      http.get(`${API}/payroll/starter-template`, () => HttpResponse.json({ code: 'VN_STANDARD', version: '2027.1', components: [], structures: [], glMappings: {} })),
      http.get(`${API}/payroll/starter-template/applications`, () => HttpResponse.json([])),
      http.post(`${API}/payroll/starter-template/apply`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(result);
      }),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<StarterTemplatePage />);
    await user.click(await screen.findByRole('button', { name: 'Áp dụng' }));
    const box = await screen.findByTestId('template-result');
    expect(within(box).getByText('BONUS_KPI')).toBeInTheDocument();
    expect(within(box).getByText('tạo mới 1, đã có 1')).toBeInTheDocument();
    expect(body).toMatchObject({ chartOfAccounts: 'TT99', legalEntityId: null });
  });
});

describe('Cost estimate and FX policies (BR-PAY-124/013)', () => {
  it('estimates a gross salary', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.post(`${API}/payroll/cost-estimates`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({
          basis: 'GROSS', gross: 20000000, net: 17000000, employeeInsurance: 2100000, pit: 900000, employerInsurance: 4300000, tradeUnionFee: 400000,
          employerCost: 24700000, asOf: '2027-01-01', lines: [], warnings: [],
        });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CostEstimatePage />);
    await user.type(await screen.findByLabelText('Amount'), '20000000');
    await user.click(screen.getByRole('button', { name: /Estimate/ }));
    await waitFor(() => expect(screen.getByTestId('estimate-gross').textContent).toMatch(/20[.,]000[.,]000/));
    expect(body).toMatchObject({ basis: 'GROSS', amount: 20000000, taxResidency: 'RESIDENT', insured: true });
  });

  it('lists the FX policies', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/payroll/fx-policies`, () =>
        HttpResponse.json([{ id: 'p1', legalEntityId: null, rateType: 'BANK_BUY', rateDateRule: 'PAY_DATE', validFrom: '2027-01-01', validTo: null, version: 0 }]),
      ),
    );
    await changeLanguage('vi');
    renderPage(<FxPoliciesPage />);
    expect(await screen.findByText('Tỷ giá mua')).toBeInTheDocument();
    expect(screen.getByText('Toàn tenant')).toBeInTheDocument();
  });
});

import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { Run } from '../runs/api';
import type { BonusRule, CloseRule, EligibilitySummary, Reversal } from './api';
import { BonusRulesPage } from './BonusRulesPage';
import { CloseRulesPage } from './CloseRulesPage';
import { RunControlTab } from './RunControlTab';

const RUN = '018f0000-0000-7000-8000-000000000c01';
const REV = '018f0000-0000-7000-8000-000000000c02';

const paidRun = {
  id: RUN,
  runNo: 'R-2027-01',
  runType: 'REGULAR',
  status: 'PAID',
  subtypeCode: null,
} as unknown as Run;

const pending: Reversal = {
  id: REV,
  originalRunId: RUN,
  reason: 'Sai lương cơ bản',
  requestedBy: 'u1',
  requestedAt: '2027-02-06T03:00:00Z',
  status: 'PENDING',
};

const scope = (mode: 'LIVE' | 'SIMULATION') =>
  http.get(`${API}/payroll/run-scopes/${RUN}`, () =>
    HttpResponse.json({ runId: RUN, scopeKind: 'SUBSET', mode, population: {}, note: null }),
  );
const preview = http.get(`${API}/payroll/close-rules/runs/${RUN}/preview`, () =>
  HttpResponse.json({
    outcome: 'BLOCKED',
    findings: [{ code: 'BANK_FILE_MISSING', level: 'BLOCK', count: 1, maxCount: 0, fired: true }],
  }),
);

describe('RunControlTab', () => {
  it('shows the scope and close check of a paid run and requests a reversal with a reason', async () => {
    let body: unknown;
    let reversals: Reversal[] = [];
    server.use(
      scope('SIMULATION'),
      preview,
      http.get(`${API}/payroll/runs/${RUN}/reversals`, () => HttpResponse.json(reversals)),
      http.post(`${API}/payroll/runs/${RUN}/reversals`, async ({ request }) => {
        body = await request.json();
        reversals = [pending];
        return HttpResponse.json(pending);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RunControlTab run={paidRun} />);
    expect(await screen.findByText('Simulation')).toBeInTheDocument();
    expect(screen.getByText('Subset')).toBeInTheDocument();
    expect(await screen.findByText('The close is blocked')).toBeInTheDocument();
    expect(screen.getByText('Bank payment file not produced')).toBeInTheDocument();
    expect(await screen.findByText('No reversal requested.')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Request reversal' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Reason'), 'Sai lương cơ bản');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Sai lương cơ bản' }));
    expect(await screen.findByText('Waiting for approval')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Request reversal' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Withdraw' })).toBeInTheDocument();
  });

  it('hides the reversal actions without the reverse permission', async () => {
    server.use(
      scope('LIVE'),
      preview,
      http.get(`${API}/payroll/runs/${RUN}/reversals`, () => HttpResponse.json([pending])),
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.RUN_VIEW))),
    );
    await changeLanguage('en');
    renderPage(<RunControlTab run={paidRun} />);
    expect(await screen.findByText('Waiting for approval')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Request reversal' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Withdraw' })).not.toBeInTheDocument();
  });
});

describe('CloseRulesPage', () => {
  it('lists the catalogue in Vietnamese and saves a new level for a rule', async () => {
    let saved: unknown;
    const rule: CloseRule = {
      id: 'r1',
      legalEntityId: null,
      code: 'GL_NOT_EXPORTED',
      level: 'WARN',
      maxCount: 0,
      version: 3,
    };
    server.use(
      http.get(`${API}/core/legal-entities`, () => HttpResponse.json([])),
      http.get(`${API}/payroll/close-rules/catalogue`, () =>
        HttpResponse.json([
          { code: 'BANK_FILE_MISSING', suggestedLevel: 'BLOCK' },
          { code: 'GL_NOT_EXPORTED', suggestedLevel: 'WARN' },
        ]),
      ),
      http.get(`${API}/payroll/close-rules`, () => HttpResponse.json([rule])),
      http.put(`${API}/payroll/close-rules`, async ({ request }) => {
        saved = await request.json();
        return HttpResponse.json({ ...rule, level: 'BLOCK', version: 4 });
      }),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<CloseRulesPage />);
    expect(await screen.findByText('Chưa xuất bút toán GL')).toBeInTheDocument();
    await changeLanguage('en');
    expect(await screen.findByText('GL journal not exported')).toBeInTheDocument();

    await user.click(screen.getByRole('combobox', { name: 'Level GL_NOT_EXPORTED' }));
    await user.click(await screen.findByTitle('Block'));
    await waitFor(() =>
      expect(saved).toEqual({
        legalEntityId: null,
        ruleCode: 'GL_NOT_EXPORTED',
        level: 'BLOCK',
        maxCount: 0,
        version: 3,
      }),
    );
  });
});

describe('BonusRulesPage', () => {
  it('shows the eligibility list of a rule with its reasons and recomputes it for the legal entity', async () => {
    const LE = '018f0000-0000-7000-8000-000000000c10';
    const rule: BonusRule = {
      id: 'b1',
      code: 'T13',
      nameVi: 'Lương tháng 13',
      nameEn: '13th month',
      kind: 'THIRTEENTH_MONTH',
      legalEntityId: LE,
      componentCode: 'BONUS_13',
      basisKind: 'BASE_SALARY',
      fixedAmount: null,
      multiplier: 1,
      minServiceMonths: 3,
      excludedWorkerCategories: [],
      excludedContractTypes: [],
      leaverPolicy: 'EXCLUDED',
      prorationMethod: 'MONTHS_WORKED',
      monthMinDays: 15,
      roundingUnit: 1000,
      settlementProrata: true,
      status: 'ACTIVE',
      validFrom: '2026-01-01',
      version: 1,
    };
    const row = {
      employmentId: 'e',
      legalEntityId: LE,
      serviceMonths: 12,
      basisAmount: 12_000_000,
      status: 'COMPUTED' as const,
    };
    const summary: EligibilitySummary = {
      ruleId: 'b1',
      year: 2026,
      legalEntityId: LE,
      employees: 2,
      eligible: 1,
      totalAmount: 6_000_000,
      rows: [
        {
          ...row,
          id: 'x1',
          employeeNo: 'NV001',
          eligible: true,
          reasonCode: 'PRORATED',
          workedUnits: 6,
          prorationFactor: 0.5,
          amount: 6_000_000,
        },
        {
          ...row,
          id: 'x2',
          employeeNo: 'NV002',
          eligible: false,
          reasonCode: 'SERVICE_TOO_SHORT',
          workedUnits: 2,
          prorationFactor: 0,
          amount: 0,
        },
      ],
    };
    let computed: unknown;
    server.use(
      http.get(`${API}/core/legal-entities`, () =>
        HttpResponse.json([{ id: LE, code: 'ACME', nameVi: 'Công ty ACME' }]),
      ),
      http.get(`${API}/payroll/pay-groups`, () => HttpResponse.json([])),
      http.get(`${API}/payroll/bonus-rules`, () => HttpResponse.json([rule])),
      http.get(`${API}/payroll/bonus-rules/b1/eligibility`, () => HttpResponse.json(summary)),
      http.post(`${API}/payroll/bonus-rules/b1/eligibility`, async ({ request }) => {
        computed = await request.json();
        return HttpResponse.json(summary);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<BonusRulesPage />);
    await user.click(await screen.findByText('T13'));
    expect(await screen.findByText('NV001')).toBeInTheDocument();
    expect(screen.getAllByText('Prorated').length).toBeGreaterThan(0);
    expect(screen.getByText('Service too short')).toBeInTheDocument();
    expect(screen.getByText('1 / 2')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Compute the list' }));
    await waitFor(() => expect(computed).toEqual({ year: expect.any(Number), legalEntityId: LE }));
  });
});

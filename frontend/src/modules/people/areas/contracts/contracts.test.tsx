import { describe, expect, it } from 'vitest';
import dayjs from 'dayjs';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { EmployeeProfile } from '../../common';
import type { ContractView, DecisionLegalBasisEntry, DecisionView, ExpiringContract, ProbationDraft } from './api';
import { DecisionLegalBasesPage } from './legalBasis';
import { ContractsTab, DecisionsTab } from './tabs';
import { ContractDetailPage } from './ContractDetailPage';
import { termsToRequest } from './components';
import { DecisionDetailPage } from './DecisionDetailPage';
import { ExpiringContractsPage } from './ExpiryListPages';

const EMP = '018f0000-0000-7000-8000-0000000000e1';
const PERSON = '018f0000-0000-7000-8000-0000000000e2';
const C1 = '018f0000-0000-7000-8000-0000000000c1';
const D1 = '018f0000-0000-7000-8000-0000000000d1';
const SEP = '018f0000-0000-7000-8000-0000000000f1';

const profile: EmployeeProfile = {
  employment: { employmentId: EMP, employeeNo: 'NV0001', status: 'ACTIVE', hireDate: '2025-03-01' },
  person: { id: PERSON, fullName: 'Nguyễn Văn An', ethnicityRecorded: false, religionRecorded: false, anonymised: false, version: 1 },
  otherEmployments: [],
  primaryAssignment: null,
  tabs: {},
  asOf: '2026-11-11',
};
const props = { employmentId: EMP, personId: PERSON, profile };

const contract: ContractView = {
  id: C1,
  employmentId: EMP,
  employeeNo: 'NV0001',
  contractNo: 'HD-001',
  contractTypeCode: 'DEFINITE',
  definiteSeq: 1,
  startDate: '2025-03-01',
  endDate: '2026-02-28',
  signDate: '2025-03-01',
  status: 'ACTIVE',
  version: 2,
};

const decision: DecisionView = {
  id: D1,
  decisionNo: 'QD-007',
  decisionTypeCode: 'TRANSFER',
  employmentId: EMP,
  effectiveDate: '2026-01-01',
  status: 'APPROVED',
  version: 1,
};

const legalBases: DecisionLegalBasisEntry[] = [
  { decisionTypeCode: 'PROMOTION', legalBasis: 'Căn cứ Bộ luật Lao động;\nCăn cứ bổ nhiệm;', builtIn: true, verifyLegal: true, version: null },
  { decisionTypeCode: 'TRANSFER', legalBasis: 'Căn cứ quy chế điều chuyển;', builtIn: false, verifyLegal: false, version: 3 },
];

const lookupHandlers = [
  ...['legal-entities', 'org-units', 'job-titles', 'locations', 'grade-structures'].map((p) =>
    http.get(`${API}/core/${p}`, () => HttpResponse.json([])),
  ),
];

describe('ContractsTab', () => {
  it('shows the contract in force, the history and suspensions', async () => {
    server.use(
      ...lookupHandlers,
      http.get(`${API}/people/employments/${EMP}/contracts/current`, () => HttpResponse.json(contract)),
      http.get(`${API}/people/employments/${EMP}/contracts`, () => HttpResponse.json([contract])),
      http.get(`${API}/people/employments/${EMP}/contract-suspensions`, () =>
        HttpResponse.json([
          { id: 's1', contractId: C1, employmentId: EMP, contractNo: 'HD-001', reasonCode: 'MILITARY_SERVICE', validFrom: '2025-06-01', status: 'ENDED', returnDate: '2025-09-01', version: 1 },
        ]),
      ),
    );
    await changeLanguage('en');
    renderPage(<ContractsTab {...props} />);
    // Current card and history table load from separate queries: wait for both, not just the first.
    await waitFor(() => expect(screen.getAllByText('HD-001').length).toBeGreaterThanOrEqual(2));
    expect(screen.getAllByText('Definite-term contract').length).toBeGreaterThan(0);
    expect(await screen.findByText('Military service')).toBeInTheDocument();
  });

  it('edits a draft in sections, with the term length, probation level list and kept exception', async () => {
    const draft: ContractView = {
      ...contract,
      contractNo: null,
      status: 'DRAFT',
      definiteSeq: 2,
      startDate: '2026-03-01',
      endDate: '2027-02-28',
      probationDays: 60,
      probationLevelCode: 'COLLEGE_OR_ABOVE',
      probationPayPct: 85,
      jobTitleId: '018f0000-0000-7000-8000-0000000000a1',
      definiteExceptionCode: 'ELDERLY_WORKER',
      definiteExceptionNote: 'Người lao động cao tuổi',
    };
    let body: { version: number; terms: Record<string, unknown> } | undefined;
    server.use(
      ...lookupHandlers,
      http.get(`${API}/people/employments/${EMP}/contracts/current`, () => problem(404, 'not-found')),
      http.get(`${API}/people/employments/${EMP}/contracts`, () => HttpResponse.json([draft])),
      http.get(`${API}/people/employments/${EMP}/contract-suspensions`, () => HttpResponse.json([])),
      http.put(`${API}/people/contracts/${C1}`, async ({ request }) => {
        body = (await request.json()) as typeof body;
        return HttpResponse.json({ ...draft, version: 3 });
      }),
    );
    await changeLanguage('en');
    renderPage(<ContractsTab {...props} />);
    await userEvent.click(await screen.findByRole('button', { name: /Edit/ }));
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByText('Only a draft contract can be edited. Once signed, change its terms with an appendix.')).toBeInTheDocument();
    expect(within(drawer).getByText('This is definite-term contract no. 2.')).toBeInTheDocument();
    expect(within(drawer).getByText('Type and term')).toBeInTheDocument();
    expect(within(drawer).getByText('Term: 12 months')).toBeInTheDocument();
    expect(within(drawer).getByText('Probation ends: 29/04/2026')).toBeInTheDocument();
    expect(within(drawer).getByText('College degree or above (≤ 60 days)')).toBeInTheDocument();
    expect(within(drawer).getByText('Elderly worker')).toBeInTheDocument();

    await userEvent.click(within(drawer).getByRole('button', { name: /Save/ }));
    await waitFor(() => expect(body).toBeDefined());
    expect(body?.version).toBe(2);
    expect(body?.terms).toMatchObject({ probationLevelCode: 'COLLEGE_OR_ABOVE', probationDays: 60, probationPayPct: 85, jobTitleId: '018f0000-0000-7000-8000-0000000000a1', definiteExceptionCode: 'ELDERLY_WORKER', endDate: '2027-02-28' });
  });

  it('says so when no contract is in force (404)', async () => {
    server.use(
      ...lookupHandlers,
      http.get(`${API}/people/employments/${EMP}/contracts/current`, () => problem(404, 'not-found')),
      http.get(`${API}/people/employments/${EMP}/contracts`, () => HttpResponse.json([])),
      http.get(`${API}/people/employments/${EMP}/contract-suspensions`, () => HttpResponse.json([])),
    );
    await changeLanguage('en');
    renderPage(<ContractsTab {...props} />);
    expect(await screen.findByText('No contract in force on this date.')).toBeInTheDocument();
  });
});

describe('ContractDetailPage', () => {
  function handlers(c: ContractView) {
    return [
      ...lookupHandlers,
      http.get(`${API}/people/contracts/${C1}`, () => HttpResponse.json(c)),
      http.get(`${API}/people/contracts/${C1}/appendices`, () => HttpResponse.json([])),
      http.get(`${API}/people/employments/${EMP}/contract-suspensions`, () => HttpResponse.json([])),
    ];
  }

  it('cancels a draft with its version and shows translated problems', async () => {
    let body: unknown;
    server.use(
      ...handlers({ ...contract, status: 'DRAFT', contractNo: null }),
      http.post(`${API}/people/contracts/${C1}/cancel`, async ({ request }) => {
        body = await request.json();
        return problem(409, 'invalid-status-transition');
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ContractDetailPage contractId={C1} />);
    expect(await screen.findByText('Contract (draft)')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Record signature' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Cancel contract' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ version: 2 }));
    expect(await screen.findByText('This action is not possible in the current status.')).toBeInTheDocument();
  });

  it('records a probation result', async () => {
    let body: { result?: string; nextContract?: unknown } | undefined;
    server.use(
      ...handlers({ ...contract, contractTypeCode: 'INDEFINITE', endDate: null, probationDays: 60, probationEndDate: '2026-12-31' }),
      http.get(`${API}/people/contracts/${C1}/probation-result/draft`, () => HttpResponse.json(draft({}))),
      http.post(`${API}/people/contracts/${C1}/probation-result`, async ({ request }) => {
        body = (await request.json()) as typeof body;
        return HttpResponse.json({ contract, decisionId: D1, decisionNo: 'QD-100' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ContractDetailPage contractId={C1} />);
    await user.click(await screen.findByRole('button', { name: 'Record probation result' }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByText('Passed'));
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body?.result).toBe('PASS'));
    expect(body?.nextContract).toBeNull();
  });

  const draft = (over: Partial<ProbationDraft>): ProbationDraft => ({
    contractId: C1,
    contractNo: 'HD-1',
    contractTypeCode: 'INDEFINITE',
    agreement: false,
    probationEndDate: '2026-12-31',
    late: false,
    mode: 'DIRECT',
    payTermsMasked: false,
    ownProbation: false,
    ...over,
  });

  it('after the probation end only records a PASS with its reason (PPL-P2C-07)', async () => {
    let body: { result?: string; lateReason?: string | null } | undefined;
    server.use(
      ...handlers({ ...contract, contractTypeCode: 'INDEFINITE', endDate: null, probationDays: 60, probationEndDate: '2026-01-31' }),
      http.get(`${API}/people/contracts/${C1}/probation-result/draft`, () => HttpResponse.json(draft({ late: true, probationEndDate: '2026-01-31' }))),
      http.post(`${API}/people/contracts/${C1}/probation-result`, async ({ request }) => {
        body = (await request.json()) as typeof body;
        return HttpResponse.json({ contract, decisionId: D1, decisionNo: 'QD-101' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ContractDetailPage contractId={C1} />);
    await user.click(await screen.findByRole('button', { name: 'Record probation result' }));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText(/only a PASS can be recorded/)).toBeInTheDocument();
    await user.type(within(drawer).getByLabelText('Reason for the late result'), 'Kept working');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toMatchObject({ result: 'PASS', lateReason: 'Kept working' }));
  });

  it('records the result of a finalised probation appraisal through the appraisal (PPL-P2C-07)', async () => {
    let body: Record<string, unknown> | undefined;
    const APR = '018f0000-0000-7000-8000-0000000000a9';
    server.use(
      ...handlers({ ...contract, contractTypeCode: 'INDEFINITE', endDate: null, probationDays: 60, probationEndDate: '2026-12-31' }),
      http.get(`${API}/people/contracts/${C1}/probation-result/draft`, () =>
        HttpResponse.json(draft({ mode: 'APPRAISAL', lockedResult: 'FAIL', appraisal: { id: APR, status: 'FINALISED', recommendation: 'FAIL', version: 4 } })),
      ),
      http.post(`${API}/people/appraisals/${APR}/probation-result`, async ({ request }) => {
        body = (await request.json()) as typeof body;
        return HttpResponse.json({ result: { contract, decisionId: D1, decisionNo: 'QD-102' } });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ContractDetailPage contractId={C1} />);
    await user.click(await screen.findByRole('button', { name: 'Record probation result' }));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText(/the result follows its recommendation/)).toBeInTheDocument();
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toMatchObject({ version: 4 }));
    expect(body).not.toHaveProperty('result');
  });

  it('offers renew / convert / suspend on an active definite contract and no cancel', async () => {
    server.use(...handlers(contract));
    await changeLanguage('en');
    renderPage(<ContractDetailPage contractId={C1} />);
    expect(await screen.findByRole('button', { name: 'Renew' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Convert to indefinite' })).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: 'Suspend contract' }).length).toBeGreaterThan(0);
    expect(screen.queryByRole('button', { name: 'Cancel contract' })).not.toBeInTheDocument();
    expect(screen.getByText('Appendices')).toBeInTheDocument();
  });

  it('shows the art. 21 terms, the authorisation letter, masked pay and missing terms', async () => {
    server.use(
      ...handlers({
        ...contract,
        signatoryName: 'Lê Văn Giám',
        signatoryAuthorisationNo: '05/2026/GUQ',
        signatoryAuthorisationDate: '2026-01-02',
        terms: { workplace: 'Văn phòng Hà Nội', workingTime: '40h/week', allowances: [{ name: 'Lunch' }], defaulted: ['workplace'] },
        payTermsMasked: true,
        missingTerms: ['socialInsurance'],
      }),
    );
    await changeLanguage('en');
    renderPage(<ContractDetailPage contractId={C1} />);
    expect(await screen.findByText('05/2026/GUQ')).toBeInTheDocument();
    expect(screen.getByText('Contract terms (Labour Code art. 21)')).toBeInTheDocument();
    expect(screen.getByText('Văn phòng Hà Nội')).toBeInTheDocument();
    expect(screen.getByText('from records')).toBeInTheDocument();
    expect(screen.getAllByText('Hidden (pay permission required)').length).toBe(2);
    expect(screen.getByText('Mandatory terms still missing: Social, health and unemployment insurance.')).toBeInTheDocument();
  });
});

describe('termsToRequest', () => {
  it('sends the art. 21 terms and the authorisation letter, dropping blank allowance rows', () => {
    const body = termsToRequest({
      contractTypeCode: 'INDEFINITE',
      signatoryAuthorisationNo: '05/2026/GUQ',
      signatoryAuthorisationDate: dayjs('2026-01-02'),
      labourTerms: { workplace: ' ', workingTime: '40h', salaryAmount: 15000000, allowances: [{ name: 'Lunch', amount: 730000 }, { name: '' }] },
    });
    expect(body.signatoryAuthorisationDate).toBe('2026-01-02');
    expect(body.labourTerms).toMatchObject({ workplace: null, workingTime: '40h', salaryAmount: 15000000, allowances: [{ name: 'Lunch', amount: 730000 }] });
    expect(termsToRequest({ contractTypeCode: 'INDEFINITE', labourTerms: { allowances: [] } }).labourTerms).toBeNull();
  });
});

describe('Decisions', () => {
  it('lists decisions and issues one', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      http.get(`${API}/people/employments/${EMP}/decisions`, () => HttpResponse.json([decision])),
      http.get(`${API}/people/decision-legal-bases`, () => HttpResponse.json(legalBases)),
      http.post(`${API}/people/decisions`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...decision, id: 'd2', decisionNo: 'QD-008' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<DecisionsTab {...props} />);
    expect(await screen.findByText('QD-007')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Issue decision/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('combobox', { name: 'Decision type' }));
    await user.click(await screen.findByTitle('Promotion'));
    // the legal basis follows the catalogue of the chosen type (BR-PPL-130)
    await waitFor(() =>
      expect(within(drawer).getByRole('textbox', { name: 'Legal basis' })).toHaveValue('Căn cứ Bộ luật Lao động;\nCăn cứ bổ nhiệm;'),
    );
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toMatchObject({ employmentId: EMP, decisionTypeCode: 'PROMOTION', legalBasis: 'Căn cứ Bộ luật Lao động;\nCăn cứ bổ nhiệm;' }),
    );
    expect(typeof body?.effectiveDate).toBe('string');
  });

  it('shows a decision with sign / cancel / reissue and edits its legal basis', async () => {
    let put: Record<string, unknown> | undefined;
    server.use(
      ...lookupHandlers,
      http.get(`${API}/people/decisions/${D1}`, () => HttpResponse.json({ ...decision, legalBasis: 'Căn cứ A;\nCăn cứ B.' })),
      http.put(`${API}/people/decisions/${D1}/legal-basis`, async ({ request }) => {
        put = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...decision, legalBasis: put.legalBasis, version: 2 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<DecisionDetailPage decisionId={D1} />);
    expect(await screen.findByText('Decision QD-007')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Record signature' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Cancel decision' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reissue' })).toBeInTheDocument();
    expect(screen.getByText(/Căn cứ A;/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Edit legal basis' }));
    const drawer = await screen.findByRole('dialog');
    const box = within(drawer).getByRole('textbox', { name: 'Legal basis' });
    await user.clear(box);
    await user.type(box, 'Căn cứ C;');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(put).toEqual({ legalBasis: 'Căn cứ C;', version: 1 }));
  });

  it('hides the legal basis edit once the decision is signed', async () => {
    server.use(...lookupHandlers, http.get(`${API}/people/decisions/${D1}`, () => HttpResponse.json({ ...decision, status: 'SIGNED', legalBasis: 'Căn cứ A;' })));
    await changeLanguage('en');
    renderPage(<DecisionDetailPage decisionId={D1} />);
    expect(await screen.findByText(/Căn cứ A;/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Edit legal basis' })).not.toBeInTheDocument();
  });

  it('links a cancelled decision to the one that re-issued it (number trail)', async () => {
    const D2 = '018f0000-0000-7000-8000-0000000000d2';
    server.use(
      ...lookupHandlers,
      http.get(`${API}/people/decisions/${D1}`, () => HttpResponse.json({ ...decision, status: 'CANCELLED', replacedByDecisionId: D2 })),
      http.get(`${API}/people/decisions/${D2}`, () => HttpResponse.json({ ...decision, id: D2, decisionNo: 'QD-008', replacesDecisionId: D1 })),
    );
    await changeLanguage('en');
    renderPage(<DecisionDetailPage decisionId={D1} />);
    expect(await screen.findByText('Replaced by')).toBeInTheDocument();
    expect(await screen.findByRole('link', { name: 'QD-008' })).toBeInTheDocument();
    expect(screen.queryByText('Replaces decision')).not.toBeInTheDocument();
  });
});

describe('DecisionLegalBasesPage', () => {
  it('lists the catalogue with the verify-legal flag, edits a type and resets it', async () => {
    let saved: Record<string, unknown> | undefined;
    let resetType: string | undefined;
    server.use(
      http.get(`${API}/people/decision-legal-bases`, () => HttpResponse.json(legalBases)),
      http.put(`${API}/people/decision-legal-bases/:type`, async ({ request, params }) => {
        saved = { type: params.type, ...((await request.json()) as Record<string, unknown>) };
        return HttpResponse.json({ ...legalBases[0], builtIn: false, version: 0 });
      }),
      http.delete(`${API}/people/decision-legal-bases/:type`, ({ params }) => {
        resetType = params.type as string;
        return HttpResponse.json(legalBases[0]);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<DecisionLegalBasesPage />);
    expect(await screen.findByText('Legal basis by decision type')).toBeInTheDocument();
    expect(screen.getByText(/verify-legal/)).toBeInTheDocument();
    expect(await screen.findByText('Generic sample, needs legal review')).toBeInTheDocument();
    expect(screen.getByText('Customised for the company')).toBeInTheDocument();

    await user.click(screen.getAllByRole('button', { name: 'Edit' })[0] as HTMLElement);
    const drawer = await screen.findByRole('dialog');
    const box = within(drawer).getByRole('textbox', { name: 'Legal basis' });
    await user.clear(box);
    await user.type(box, 'Căn cứ mới;');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(saved).toEqual({ type: 'PROMOTION', legalBasis: 'Căn cứ mới;', version: null }));

    await user.click(screen.getByRole('button', { name: 'Back to default' }));
    await user.click(await screen.findByRole('button', { name: /OK|Confirm|Yes/ }));
    await waitFor(() => expect(resetType).toBe('TRANSFER'));
  });
});

describe('ExpiringContractsPage', () => {
  it('lists expiring contracts and opens a separation at expiry', async () => {
    const row: ExpiringContract = {
      contractId: C1,
      employmentId: EMP,
      employeeNo: 'NV0001',
      contractNo: 'HD-001',
      contractTypeCode: 'DEFINITE',
      definiteSeq: 2,
      endDate: '2026-12-01',
      status: 'ACTIVE',
      daysLeft: 20,
      nextMustBeIndefinite: true,
    };
    let withinDays: string | null = null;
    let posted = false;
    server.use(
      ...lookupHandlers,
      http.get(`${API}/people/contracts/expiring`, ({ request }) => {
        withinDays = new URL(request.url).searchParams.get('withinDays');
        return HttpResponse.json([row]);
      }),
      http.post(`${API}/people/contracts/${C1}/terminate-at-expiry`, () => {
        posted = true;
        return HttpResponse.json({ separation: { id: SEP, status: 'DRAFT', employmentId: EMP }, warnings: [] }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ExpiringContractsPage />);
    expect(await screen.findByText('HD-001')).toBeInTheDocument();
    expect(withinDays).toBe('60');
    expect(screen.getByText('Next contract must be indefinite')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Terminate at expiry' }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(posted).toBe(true));
  });
});

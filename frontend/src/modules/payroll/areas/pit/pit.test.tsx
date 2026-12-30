import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { Authorisation, CasualPayment, Certificate, Finalisation, MonthlyReport, PitDeclaration, ResidencyCheck } from './api';
import { PitReportsPage } from './PitReportsPage';
import { PitDeclarationsPage } from './PitDeclarationsPage';
import { PitFinalisationPage } from './PitFinalisationPage';
import { AuthorisationsPage } from './AuthorisationsPage';
import { ResidencyChecksPage } from './ResidencyChecksPage';
import { PitCertificatesPage } from './PitCertificatesPage';
import { CasualIncomePage } from './CasualIncomePage';

const LE = '018f0000-0000-7000-8000-000000000aa1';
const E1 = '018f0000-0000-7000-8000-000000000ab1';
const D1 = '018f0000-0000-7000-8000-000000000ac1';
const F1 = '018f0000-0000-7000-8000-000000000ad1';
const X1 = '018f0000-0000-7000-8000-000000000ae1';

const lookups = [http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { shortName: 'Cty A' } }]))];

describe('PitReportsPage', () => {
  it('shows the monthly report of the first legal entity and the tax-code problems', async () => {
    const report: MonthlyReport = {
      legalEntityId: LE,
      taxMonth: '2026-11-01',
      headcount: 1,
      taxable: 30000000,
      pit: 1500000,
      rows: [
        {
          employmentId: E1,
          employeeNo: 'NV001',
          fullName: 'Nguyễn Văn A',
          residency: 'RESIDENT',
          method: 'PROGRESSIVE',
          familyApplied: true,
          dependants: 1,
          taxable: 30000000,
          exempt: 730000,
          insurance: 3150000,
          familyDeduction: 17600000,
          otherDeductions: 0,
          assessable: 9250000,
          pit: 1500000,
          borneByEmployer: 0,
          runs: 1,
        },
      ],
    };
    let monthly: URL | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pit/reports/monthly`, ({ request }) => {
        monthly = new URL(request.url);
        return HttpResponse.json(report);
      }),
      http.get(`${API}/payroll/pit/tax-code-check`, () =>
        HttpResponse.json({ legalEntityId: LE, month: '2026-11-01', checked: 5, problems: [{ employmentId: E1, personId: 'p', employeeNo: 'NV001', fullName: 'Nguyễn Văn A', code: 'tax-code-missing', taxCodeLast4: null }] }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PitReportsPage />);
    expect(await screen.findByText('NV001')).toBeInTheDocument();
    expect(screen.getByText('Progressive')).toBeInTheDocument();
    expect(monthly?.searchParams.get('legalEntityId')).toBe(LE);
    expect(monthly?.searchParams.get('month')).toMatch(/^\d{4}-\d{2}-01$/);

    await user.click(screen.getByRole('tab', { name: 'Tax-code check' }));
    expect(await screen.findByText('No tax code')).toBeInTheDocument();
    expect(screen.getByText('5 employees checked, 1 with a problem.')).toBeInTheDocument();
  });
});

describe('PitDeclarationsPage', () => {
  const declaration: PitDeclaration = {
    id: D1,
    legalEntityId: LE,
    formCode: '05_KK',
    periodType: 'MONTH',
    periodStart: '2026-10-01',
    periodEnd: '2026-10-31',
    supplementary: false,
    supplementSeq: 0,
    status: 'EXPORTED',
    headcount: 12,
    taxableTotal: 300000000,
    pitTotal: 9000000,
    indicators: [],
    notes: [],
    version: 2,
  };

  it('lists the returns of the year and records the submission of an exported one', async () => {
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pit/declarations`, () => HttpResponse.json([declaration])),
      http.post(`${API}/payroll/pit/declarations/${D1}/submitted`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...declaration, status: 'SUBMITTED', submissionRef: 'TB-123' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PitDeclarationsPage />);
    expect(await screen.findByText('10/2026')).toBeInTheDocument();
    expect(screen.getByText('Original')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Mark submitted' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Submission reference'), 'TB-123');
    await user.click(within(modal).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ submissionRef: 'TB-123' }));
  });

  it('marks a supplementary DRAFT generated from retro pay and lets it be cancelled (PAY-P2-18)', async () => {
    const retro: PitDeclaration = {
      ...declaration,
      id: X1,
      supplementary: true,
      supplementSeq: 1,
      status: 'DRAFT',
      triggerSource: 'PIT_RETRO',
      retro: { count: 1, taxableDelta: 2000000, taxDelta: 400000 },
    };
    server.use(...lookups, http.get(`${API}/payroll/pit/declarations`, () => HttpResponse.json([declaration, retro])));
    await changeLanguage('en');
    renderPage(<PitDeclarationsPage />);
    expect(await screen.findByText('From retro pay')).toBeInTheDocument();
    expect(screen.getByText('Supplementary #1')).toBeInTheDocument();
    expect(screen.getByText('Draft')).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: 'Cancel' })).toHaveLength(1);
  });
});

describe('PitFinalisationPage', () => {
  const finalisation: Finalisation = {
    id: F1,
    legalEntityId: LE,
    taxYear: new Date().getFullYear() - 1,
    status: 'CALCULATED',
    supplementary: false,
    supplementSeq: 0,
    employees: 1,
    pitDueTotal: 12000000,
    pitWithheldTotal: 12500000,
    refundTotal: 500000,
    payableTotal: 0,
    lines: [
      {
        id: 'l1',
        annexCode: '05_1',
        authorised: true,
        employmentId: E1,
        employeeNo: 'NV001',
        fullName: 'Nguyễn Văn A',
        nonResident: false,
        selfMonths: 12,
        dependantMonths: 12,
        pitDue: 12000000,
        pitWithheld: 12500000,
        refund: 500000,
        payable: 0,
        missingMonths: [],
        notes: [],
        adjustmentStatus: 'NONE',
      },
    ],
    version: 1,
  };

  it('offers to calculate when the year has no finalisation yet', async () => {
    let url: URL | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pit/finalisations`, () => problem(404, 'not-found')),
      http.post(`${API}/payroll/pit/finalisations/calculate`, ({ request }) => {
        url = new URL(request.url);
        return HttpResponse.json(finalisation);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PitFinalisationPage />);
    expect(await screen.findByText(/No finalisation for/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Calculate/ }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(url?.searchParams.get('taxYear')).toBe(String(new Date().getFullYear() - 1)));
    expect(url?.searchParams.get('legalEntityId')).toBe(LE);
  });

  it('shows a calculated finalisation and approves it', async () => {
    let approved = false;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pit/finalisations`, () => HttpResponse.json(finalisation)),
      http.post(`${API}/payroll/pit/finalisations/${F1}/approve`, () => {
        approved = true;
        return HttpResponse.json({ ...finalisation, status: 'APPROVED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PitFinalisationPage />);
    expect(await screen.findByText('NV001')).toBeInTheDocument();
    expect(screen.getByText('05-1')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Approve' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(approved).toBe(true));
  });
});

describe('AuthorisationsPage', () => {
  const auth: Authorisation = {
    id: 'a1',
    employmentId: E1,
    employeeNo: 'NV001',
    fullName: 'Nguyễn Văn A',
    legalEntityId: LE,
    taxYear: 2025,
    eligible: false,
    reasons: ['CONTRACT_LT_3M'],
    override: false,
    status: 'NOT_ELIGIBLE',
    version: 1,
  };

  it('evaluates eligibility and reports the counts', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pit/finalisation-authorisations`, () => HttpResponse.json([auth])),
      http.post(`${API}/payroll/pit/finalisation-authorisations/evaluate`, () =>
        HttpResponse.json({ legalEntityId: LE, taxYear: 2025, asOf: '2026-12-05', frozen: false, evaluated: 10, eligible: 9, notEligible: 1, byStatus: {} }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AuthorisationsPage />);
    expect(await screen.findByText('Not eligible')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Evaluate eligibility' }));
    expect(await screen.findByText('10 employees evaluated: 9 eligible, 1 not eligible.')).toBeInTheDocument();
  });

  it('hides the actions without the PIT update permission', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.PIT_VIEW))),
      http.get(`${API}/payroll/pit/finalisation-authorisations`, () => HttpResponse.json([auth])),
    );
    await changeLanguage('en');
    renderPage(<AuthorisationsPage />);
    expect(await screen.findByText('NV001')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Evaluate eligibility' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Override' })).not.toBeInTheDocument();
  });
});

describe('ResidencyChecksPage', () => {
  it('sends an open mismatch to People', async () => {
    const check: ResidencyCheck = {
      id: X1,
      employmentId: E1,
      personId: 'p1',
      employeeNo: 'NV009',
      fullName: 'John Smith',
      taxYear: new Date().getFullYear(),
      asOf: '2026-12-01',
      daysInCalendarYear: 190,
      computedResidency: 'RESIDENT',
      computedBasis: 'CALENDAR_YEAR',
      peopleResidency: 'NON_RESIDENT',
      mismatch: true,
      status: 'OPEN',
      version: 1,
    };
    let sent = false;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pit/residency-checks`, () => HttpResponse.json([check])),
      http.post(`${API}/payroll/pit/residency-checks/${X1}/send`, () => {
        sent = true;
        return HttpResponse.json({ ...check, status: 'SENT' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ResidencyChecksPage />);
    expect(await screen.findByText('John Smith')).toBeInTheDocument();
    expect(screen.getByText('Non-resident')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Send to People' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(sent).toBe(true));
  });
});

describe('PitCertificatesPage', () => {
  it('cancels a certificate with a reason', async () => {
    const cert: Certificate = {
      id: 'c1',
      seriesId: 's1',
      templateCode: 'CTT56',
      symbol: 'AA/26T',
      certNo: 1,
      number: 'AA/26T-0000001',
      legalEntityId: LE,
      issueDate: '2026-12-01',
      recipientKind: 'EMPLOYEE',
      employmentId: E1,
      employeeNo: 'NV001',
      recipientName: 'Nguyễn Văn A',
      taxYear: new Date().getFullYear(),
      fromMonth: '2026-01-01',
      toMonth: '2026-11-01',
      pitWithheld: 1500000,
      pdfDocumentId: 'doc1',
      status: 'ISSUED',
      version: 1,
    };
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pit/certificates`, () => HttpResponse.json([cert])),
      http.get(`${API}/payroll/pit/certificate-series`, () =>
        HttpResponse.json([{ id: 's1', legalEntityId: LE, templateCode: 'CTT56', symbol: 'AA/26T', lastNo: 1, status: 'ACTIVE', version: 1 }]),
      ),
      http.post(`${API}/payroll/pit/certificates/c1/cancel`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...cert, status: 'CANCELLED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PitCertificatesPage />);
    expect(await screen.findByText('AA/26T-0000001')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Cancel certificate' }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('button', { name: 'Cancel certificate' }));
    expect(await within(modal).findByText('Enter a reason')).toBeInTheDocument();
    await user.type(within(modal).getByLabelText('Reason'), 'Sai số tiền');
    await user.click(within(modal).getByRole('button', { name: 'Cancel certificate' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Sai số tiền' }));
  });
});

describe('CasualIncomePage', () => {
  it('approves a draft payment with its version', async () => {
    const payment: CasualPayment = {
      id: 'pm1',
      casualPayeeId: 'cp1',
      payeeName: 'Trần Thị B',
      legalEntityId: LE,
      paymentDate: '2026-11-20',
      taxMonth: '2026-11-01',
      contractRef: 'HD-01',
      grossAmount: 5000000,
      withholdingMethod: 'FLAT_10',
      withholdingRate: 0.1,
      pitAmount: 500000,
      netAmount: 4500000,
      status: 'DRAFT',
      version: 3,
      warnings: [],
    };
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/casual/payees`, () => HttpResponse.json([])),
      http.get(`${API}/payroll/casual/payments`, () => HttpResponse.json([payment])),
      http.post(`${API}/payroll/casual/payments/pm1/approve`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...payment, status: 'APPROVED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CasualIncomePage />);
    expect(await screen.findByText('Trần Thị B')).toBeInTheDocument();
    expect(screen.getByText('Flat rate (10%)')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Approve' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ version: 3 }));
  });
});

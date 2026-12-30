import { afterEach, describe, expect, it, vi } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meFixture, meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { reauthenticate } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import type { Payslip } from '../payslips/api';
import type { Loan } from '../loans/api';
import { MyPayslipsPage } from './MyPayslipsPage';
import { MyTaxPage } from './MyTaxPage';
import { MyLoansPage } from './MyLoansPage';

vi.mock('@/shared/auth', async (importOriginal) => ({
  ...(await importOriginal<Record<string, unknown>>()),
  reauthenticate: vi.fn(),
}));

afterEach(() => {
  vi.mocked(reauthenticate).mockClear();
  window.history.replaceState({}, '', '/');
});

const E1 = '018f0000-0000-7000-8000-000000000ba1';
const S1 = '018f0000-0000-7000-8000-000000000bb1';
const year = new Date().getFullYear();

const employments = http.get(`${API}/people/me/employments`, () =>
  HttpResponse.json([{ employment: { employmentId: E1, employeeNo: 'NV001', status: 'ACTIVE' }, assignments: [], contracts: [], decisions: [], salaryVisible: false }]),
);

const payslip: Payslip = {
  id: S1,
  runId: 'r1',
  runNo: 'PR-2026-11-001',
  runType: 'REGULAR',
  employmentId: E1,
  employeeNo: 'NV001',
  fullName: 'Nguyễn Văn A',
  legalEntityId: 'le',
  periodMonth: '2026-11-01',
  payDate: '2026-12-05',
  status: 'PUBLISHED',
  needsPrint: false,
  documentId: 'doc1',
  content: {
    format: 'pay.payslip/1',
    header: { employeeNo: 'NV001', fullName: 'Nguyễn Văn A', periodMonth: '2026-11-01', runNo: 'PR-2026-11-001', runType: 'REGULAR', currencyCode: 'VND' },
    sections: [{ code: 'EARNINGS', nameVi: 'Thu nhập', nameEn: 'Earnings', total: 20000000, lines: [{ code: 'BASE', nameVi: 'Lương cơ bản', nameEn: 'Base salary', amount: 20000000 }] }],
    totals: { gross: 20000000, insurance: 2100000, tradeUnion: 0, pit: 800000, deductions: 0, net: 17100000, employerContributions: 0 },
    leave: [],
    loans: [],
  },
};

describe('MyPayslipsPage', () => {
  it('lists my payslips for my employment, shows one and opens its PDF', async () => {
    let listUrl: URL | undefined;
    const opened: string[] = [];
    const original = window.open;
    window.open = ((url: string) => {
      opened.push(url);
      return null;
    }) as typeof window.open;
    server.use(
      employments,
      http.get(`${API}/payroll/payslips/ess`, ({ request }) => {
        listUrl = new URL(request.url);
        // the list has no content, only its totals (FE-BUG-018)
        return HttpResponse.json([{ ...payslip, content: null, grossAmount: 20000000, netAmount: 17100000 }]);
      }),
      http.get(`${API}/payroll/payslips/ess/preference`, () => HttpResponse.json({ employmentId: E1, passwordSet: false, channel: 'EMAIL_PDF' })),
      http.get(`${API}/payroll/payslips/ess/${S1}`, () => HttpResponse.json(payslip)),
      http.get(`${API}/payroll/payslips/ess/${S1}/pdf`, () => HttpResponse.json({ url: 'https://files.test/p.pdf', expiresAt: '2026-12-05T01:00:00Z' })),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyPayslipsPage />);
    expect(await screen.findByRole('button', { name: '11/2026' })).toBeInTheDocument();
    expect(listUrl?.searchParams.get('employmentId')).toBe(E1);
    expect(screen.getByText('17.100.000')).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Note' })).toBeInTheDocument();
    expect(screen.getByText(/default password of the company/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /PDF/ }));
    await waitFor(() => expect(opened).toEqual(['https://files.test/p.pdf']));
    await user.click(screen.getByRole('button', { name: '11/2026' }));
    expect(await within(await screen.findByRole('dialog')).findByText('Base salary')).toBeInTheDocument();
    window.open = original;
  });

  it('labels the payslip of a reversed run in the list and in the payslip (PAY-P2-12)', async () => {
    const reversed = { ...payslip, runReversed: true };
    server.use(
      employments,
      http.get(`${API}/payroll/payslips/ess`, () => HttpResponse.json([{ ...reversed, content: null, netAmount: 17100000 }])),
      http.get(`${API}/payroll/payslips/ess/preference`, () => HttpResponse.json({ employmentId: E1, passwordSet: false, channel: 'EMAIL_PDF' })),
      http.get(`${API}/payroll/payslips/ess/${S1}`, () => HttpResponse.json(reversed)),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<MyPayslipsPage />);
    expect(await screen.findByText('Đã đảo ngược')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: '11/2026' }));
    expect(await within(await screen.findByRole('dialog')).findByText(/đã được đảo ngược/)).toBeInTheDocument();
    await changeLanguage('en');
  });

  it('sets a payslip password, checking the confirmation, and shows the rejected rules', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      employments,
      http.get(`${API}/payroll/payslips/ess`, () => HttpResponse.json([])),
      http.get(`${API}/payroll/payslips/ess/preference`, () => HttpResponse.json({ employmentId: E1, passwordSet: false, channel: 'EMAIL_PDF' })),
      http.put(`${API}/payroll/payslips/ess/password`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return problem(422, 'payslip-password-rejected');
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyPayslipsPage />);
    await user.click(await screen.findByRole('button', { name: 'Set a password' }));
    await user.type(screen.getByLabelText('New password'), 'Secret#2026');
    await user.type(screen.getByLabelText('Type it again'), 'Secret#2027');
    await user.click(screen.getByRole('button', { name: 'Save the password' }));
    expect(await screen.findByText('The two passwords differ')).toBeInTheDocument();
    const again = screen.getByLabelText('Type it again');
    await user.clear(again);
    await user.type(again, 'Secret#2026');
    await user.click(screen.getByRole('button', { name: 'Save the password' }));
    await waitFor(() => expect(body).toEqual({ employmentId: E1, password: 'Secret#2026' }));
    expect(await screen.findByText(/does not meet the rules/)).toBeInTheDocument();
  });

  it('asks for a step-up login when saving the password needs it, and reopens the form on the way back', async () => {
    server.use(
      employments,
      http.get(`${API}/payroll/payslips/ess`, () => HttpResponse.json([])),
      http.get(`${API}/payroll/payslips/ess/preference`, () => HttpResponse.json({ employmentId: E1, passwordSet: false, channel: 'EMAIL_PDF' })),
      http.put(`${API}/payroll/payslips/ess/password`, () => problem(403, 'step-up-required')),
    );
    window.history.replaceState({}, '', '/ess/payroll/payslips');
    await changeLanguage('en');
    const user = userEvent.setup();
    const { unmount } = renderPage(<MyPayslipsPage />);
    await user.click(await screen.findByRole('button', { name: 'Set a password' }));
    await user.type(screen.getByLabelText('New password'), 'Secret#2026');
    await user.type(screen.getByLabelText('Type it again'), 'Secret#2026');
    await user.click(screen.getByRole('button', { name: 'Save the password' }));
    expect(await screen.findByText('Strong authentication required')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Sign in again (strong authentication)' }));
    expect(reauthenticate).toHaveBeenCalledWith('/ess/payroll/payslips?payslipPassword=set', { acr: 'step-up' });
    unmount();

    // back from the login: the password form is open again
    window.history.replaceState({}, '', '/ess/payroll/payslips?payslipPassword=set');
    renderPage(<MyPayslipsPage />);
    expect(await screen.findByLabelText('New password')).toBeInTheDocument();
  });

  it('asks for a step-up login when resetting the password needs it', async () => {
    server.use(
      employments,
      http.get(`${API}/payroll/payslips/ess`, () => HttpResponse.json([])),
      http.get(`${API}/payroll/payslips/ess/preference`, () => HttpResponse.json({ employmentId: E1, passwordSet: true, passwordSetAt: '2026-10-01T00:00:00Z', channel: 'EMAIL_PDF' })),
      http.delete(`${API}/payroll/payslips/ess/password`, () => problem(403, 'step-up-required')),
    );
    window.history.replaceState({}, '', '/ess/payroll/payslips');
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyPayslipsPage />);
    await user.click(await screen.findByRole('button', { name: 'Remove my password' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await user.click(await screen.findByRole('button', { name: 'Sign in again (strong authentication)' }));
    expect(reauthenticate).toHaveBeenCalledWith('/ess/payroll/payslips', { acr: 'step-up' });
  });

  it('changes the delivery channel', async () => {
    let body: unknown;
    server.use(
      employments,
      http.get(`${API}/payroll/payslips/ess`, () => HttpResponse.json([])),
      http.get(`${API}/payroll/payslips/ess/preference`, () => HttpResponse.json({ employmentId: E1, passwordSet: true, passwordSetAt: '2026-10-01T00:00:00Z', channel: 'EMAIL_PDF' })),
      http.put(`${API}/payroll/payslips/ess/preference`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ employmentId: E1, passwordSet: true, channel: 'ESS_ONLY' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyPayslipsPage />);
    expect(await screen.findByText(/protected by your own password/)).toBeInTheDocument();
    await user.click(screen.getByLabelText('Only here, no e-mail'));
    await waitFor(() => expect(body).toEqual({ employmentId: E1, channel: 'ESS_ONLY' }));
  });

  it('falls back to the employment linked to the user and says so when there is none', async () => {
    server.use(http.get(`${API}/people/me/employments`, () => problem(403, 'forbidden')), http.get(`${API}/core/me`, () => HttpResponse.json(meFixture)));
    await changeLanguage('en');
    renderPage(<MyPayslipsPage />);
    expect(await screen.findByText(/not linked to an employment/)).toBeInTheDocument();
  });
});

describe('MyTaxPage', () => {
  const base = [
    employments,
    http.get(`${API}/payroll/pit/ess/income-summary`, () =>
      HttpResponse.json({
        statement: {
          employmentId: E1,
          taxYear: year,
          taxable: 200000000,
          insurance: 21000000,
          familyDeduction: 132000000,
          pit: 4000000,
          months: [{ taxMonth: `${year}-01-01`, source: 'PAYROLL', taxable: 20000000, insurance: 2100000, familyDeduction: 11000000, otherDeductions: 0, assessable: 6900000, pit: 400000 }],
        },
        finalisation: null,
      }),
    ),
  ];

  it('shows the income and PIT of the year', async () => {
    server.use(...base);
    await changeLanguage('en');
    renderPage(<MyTaxPage />);
    expect(await screen.findByText(`01/${year}`)).toBeInTheDocument();
    expect(screen.getAllByText('Taxable income').length).toBeGreaterThan(0);
  });

  it('submits a commitment 08/CK-TNCN', async () => {
    let body: unknown;
    server.use(
      ...base,
      http.get(`${API}/payroll/pit/ess/commitments`, () => HttpResponse.json([])),
      http.post(`${API}/payroll/pit/ess/commitments`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ id: 'c1', taxYear: year, estimatedIncome: 100000000, hasTaxCode: true, status: 'VALID', submittedVia: 'ESS', version: 0 }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyTaxPage />);
    await user.click(await screen.findByRole('tab', { name: 'Commitment 08/CK-TNCN' }));
    expect(await screen.findByText('You have no commitment for this year')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Estimated income of the year'), '100000000');
    await user.click(screen.getByRole('button', { name: 'Submit the commitment' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ employmentId: E1, taxYear: year, estimatedIncome: 100000000 }));
  });

  it('authorises the PIT finalisation with the other-income declaration and re-authenticates on a step-up refusal', async () => {
    let body: unknown;
    server.use(
      ...base,
      http.get(`${API}/payroll/pit/ess/finalisation-authorisation`, () =>
        HttpResponse.json({ employmentId: E1, taxYear: year, eligible: true, reasons: [], status: 'PENDING', version: 0 }),
      ),
      http.post(`${API}/payroll/pit/ess/finalisation-authorisation`, async ({ request }) => {
        body = await request.json();
        return problem(403, 'step-up-required');
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyTaxPage />);
    await user.click(await screen.findByRole('tab', { name: 'PIT finalisation' }));
    await user.click(await screen.findByRole('button', { name: 'Authorise the employer' }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByLabelText('No other income'));
    await user.click(within(modal).getByRole('button', { name: 'Authorise the employer' }));
    await waitFor(() => expect(body).toEqual({ employmentId: E1, taxYear: year, decision: 'AUTHORISE', otherIncome: 'NONE' }));
    expect(await within(modal).findByText('Strong authentication required')).toBeInTheDocument();
    await user.click(within(modal).getByRole('button', { name: 'Sign in again (strong authentication)' }));
    expect(reauthenticate).toHaveBeenCalledWith(`/?tab=finalisation&year=${year}`, { acr: 'step-up' });
  });

  it('comes back from the step-up login on the PIT finalisation tab of the year', async () => {
    server.use(
      ...base,
      http.get(`${API}/payroll/pit/ess/finalisation-authorisation`, () =>
        HttpResponse.json({ employmentId: E1, taxYear: year - 1, eligible: true, reasons: [], status: 'PENDING', version: 0 }),
      ),
    );
    window.history.replaceState({}, '', `/ess/payroll/tax?tab=finalisation&year=${year - 1}`);
    await changeLanguage('en');
    renderPage(<MyTaxPage />);
    expect(await screen.findByRole('button', { name: 'Authorise the employer' })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'PIT finalisation', selected: true })).toBeInTheDocument();
    expect(screen.getByText(String(year - 1))).toBeInTheDocument();
  });

  it('shows the authorisation but no decision buttons without the submit permission', async () => {
    server.use(
      ...base,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.PIT_SELF))),
      http.get(`${API}/payroll/pit/ess/finalisation-authorisation`, () =>
        HttpResponse.json({ employmentId: E1, taxYear: year, eligible: true, reasons: [], status: 'PENDING', version: 0 }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyTaxPage />);
    await user.click(await screen.findByRole('tab', { name: 'PIT finalisation' }));
    expect(await screen.findByText('Waiting for your decision')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Authorise the employer' })).not.toBeInTheDocument();
  });
});

describe('MyLoansPage', () => {
  it('lists my loans with what is still owed', async () => {
    const loan: Loan = {
      id: 'l1',
      employmentId: E1,
      legalEntityId: 'le',
      loanNo: 'VAY-001',
      loanType: 'SALARY_ADVANCE',
      principal: 6000000,
      outstanding: 4000000,
      startMonth: '2026-10-01',
      status: 'ACTIVE',
      version: 1,
      schedule: [],
      transactions: [],
    };
    server.use(employments, http.get(`${API}/payroll/ess/loans`, () => HttpResponse.json([loan])));
    await changeLanguage('en');
    renderPage(<MyLoansPage />);
    expect(await screen.findByText('VAY-001')).toBeInTheDocument();
    expect(screen.getByText('Salary advance')).toBeInTheDocument();
    expect(screen.getByText(/still owed 4[.,]000[.,]000/)).toBeInTheDocument();
  });

  it('says when I have no loan', async () => {
    server.use(employments, http.get(`${API}/payroll/ess/loans`, () => HttpResponse.json([])));
    await changeLanguage('en');
    renderPage(<MyLoansPage />);
    expect(await screen.findByText('You have no loan or advance')).toBeInTheDocument();
  });
});

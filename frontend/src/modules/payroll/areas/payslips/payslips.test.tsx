import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { Payslip } from './api';
import { PayslipsPage } from './PayslipsPage';

const R1 = '018f0000-0000-7000-8000-0000000007a1';
const R2 = '018f0000-0000-7000-8000-0000000007a2';
const S1 = '018f0000-0000-7000-8000-0000000007b1';
const E1 = '018f0000-0000-7000-8000-0000000007c1';

const runs = [
  { id: R1, runNo: 'PR-2026-11-001', payGroupId: 'g', legalEntityId: 'le', periodMonth: '2026-11-01', runType: 'REGULAR', status: 'APPROVED' },
  { id: R2, runNo: 'PR-2026-11-002', payGroupId: 'g', legalEntityId: 'le', periodMonth: '2026-11-01', runType: 'BONUS', status: 'CALCULATED' },
];

const payslip: Payslip = {
  id: S1,
  runId: R1,
  runNo: 'PR-2026-11-001',
  runType: 'REGULAR',
  employmentId: E1,
  employeeNo: 'NV001',
  fullName: 'Nguyễn Văn A',
  legalEntityId: 'le',
  periodMonth: '2026-11-01',
  payDate: '2026-12-05',
  status: 'PUBLISHED',
  publishedAt: '2026-12-05T01:00:00Z',
  needsPrint: false,
  documentId: 'doc1',
  content: {
    format: 'pay.payslip/1',
    header: { employeeNo: 'NV001', fullName: 'Nguyễn Văn A', periodMonth: '2026-11-01', payDate: '2026-12-05', runNo: 'PR-2026-11-001', runType: 'REGULAR', currencyCode: 'VND', paidDays: 22 },
    sections: [
      {
        code: 'EARNINGS',
        nameVi: 'Thu nhập',
        nameEn: 'Earnings',
        total: 20000000,
        lines: [{ code: 'BASE_SALARY', nameVi: 'Lương cơ bản', nameEn: 'Base salary', amount: 20000000, quantity: 22 }],
      },
    ],
    totals: { gross: 20000000, insurance: 2100000, tradeUnion: 0, pit: 800000, deductions: 0, net: 17100000, employerContributions: 4300000 },
    ytd: { taxYear: 2026, gross: 220000000, taxable: 200000000, insurance: 23100000, pit: 8800000, net: 188100000 },
    leave: [
      { leaveTypeCode: 'ANNUAL', leaveYear: 2026, remaining: 1, nameVi: 'Nghỉ phép năm', nameEn: 'Annual leave' },
      { leaveTypeCode: 'TOIL', leaveYear: 2026, remaining: 2 },
    ],
    loans: [{ loanNo: 'L-001', loanType: 'SALARY_ADVANCE', recovered: 1000000, outstanding: 2000000 }],
    loanOutstanding: 2000000,
  },
};

const base = [
  http.get(`${API}/payroll/runs`, () => HttpResponse.json(runs)),
  http.get(`${API}/payroll/payslips`, ({ request }) => HttpResponse.json(new URL(request.url).searchParams.get('runId') === R1 ? [payslip] : [])),
  http.get(`${API}/payroll/payslips/runs/${R1}/print-list`, () => HttpResponse.json([])),
  http.get(`${API}/payroll/payslips/runs/${R1}/print-batches`, () => HttpResponse.json([])),
];

describe('PayslipsPage', () => {
  it('opens on the newest approved run, lists its payslips and issues them', async () => {
    let issued = false;
    server.use(
      ...base,
      http.post(`${API}/payroll/payslips/runs/${R1}/issue`, () => {
        issued = true;
        return HttpResponse.json({ runId: R1, issued: 3, kept: 1, superseded: 0, withdrawn: 0, pdfGenerated: 3, pdfFailed: 0 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PayslipsPage />);
    expect(await screen.findByText('NV001')).toBeInTheDocument();
    expect(screen.getByText('Published')).toBeInTheDocument();
    expect(screen.getByText(/PR-2026-11-001 · 11\/2026/)).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Issue payslips/ }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(issued).toBe(true));
    expect(await screen.findByText(/Issued 3, unchanged 1/)).toBeInTheDocument();
  });

  it('shows a payslip with its content and deliveries and sends it again', async () => {
    let resent = false;
    server.use(
      ...base,
      http.get(`${API}/payroll/payslips/${S1}`, () => HttpResponse.json(payslip)),
      http.get(`${API}/payroll/payslips/${S1}/deliveries`, () =>
        HttpResponse.json([{ id: 'd1', channel: 'EMAIL_PDF', attemptNo: 1, status: 'BOUNCED', errorCode: null, createdAt: '2026-12-05T01:00:00Z' }]),
      ),
      http.post(`${API}/payroll/payslips/${S1}/resend`, () => {
        resent = true;
        return HttpResponse.json({ id: 'd2', channel: 'EMAIL_PDF', attemptNo: 2, status: 'QUEUED', createdAt: '2026-12-05T02:00:00Z' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PayslipsPage />);
    await user.click(await screen.findByRole('button', { name: 'NV001' }));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('Base salary')).toBeInTheDocument();
    expect(within(drawer).getByText('Year to date 2026')).toBeInTheDocument();
    expect(within(drawer).getByText('Salary advance')).toBeInTheDocument();
    // FE-BUG-033: leave types by name (a payslip issued before names were carried falls back to the code's label)
    expect(within(drawer).getByText('Annual leave 2026')).toBeInTheDocument();
    expect(within(drawer).getByText('Time off in lieu 2026')).toBeInTheDocument();
    expect(await within(drawer).findByText('Bounced')).toBeInTheDocument();
    await user.click(within(drawer).getByRole('button', { name: /Send again/ }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(resent).toBe(true));
  });

  it('creates the print batches of the payslips waiting to be printed', async () => {
    let printed = false;
    server.use(
      http.get(`${API}/payroll/payslips/runs/${R1}/print-list`, () => HttpResponse.json([{ ...payslip, needsPrint: true }])),
      ...base,
      http.post(`${API}/payroll/payslips/runs/${R1}/print-batches`, () => {
        printed = true;
        return HttpResponse.json([{ id: 'b1', runId: R1, legalEntityId: 'le', payGroupId: 'g', batchNo: 1, payslipCount: 1, createdAt: '2026-12-05T03:00:00Z' }]);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PayslipsPage />);
    await user.click(await screen.findByRole('tab', { name: 'Printing' }));
    expect(await screen.findByRole('button', { name: 'Do not print' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Create print batches/ }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(printed).toBe(true));
  });

  it('hides issuing and printing from a viewer and shows a refused resend', async () => {
    server.use(
      ...base,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.PAYSLIP_VIEW))),
      http.get(`${API}/payroll/payslips/${S1}`, () => HttpResponse.json(payslip)),
      http.get(`${API}/payroll/payslips/${S1}/deliveries`, () => problem(404, 'payslip')),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PayslipsPage />);
    expect(await screen.findByText('NV001')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Issue payslips/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('tab', { name: 'Printing' })).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'NV001' }));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('Base salary')).toBeInTheDocument();
    expect(within(drawer).queryByRole('button', { name: /Send again/ })).not.toBeInTheDocument();
    expect(within(drawer).queryByRole('switch')).not.toBeInTheDocument();
  });

  it('says so when there is no approved run', async () => {
    server.use(http.get(`${API}/payroll/runs`, () => HttpResponse.json([runs[1]])));
    await changeLanguage('en');
    renderPage(<PayslipsPage />);
    expect(await screen.findByText(/no approved payroll run yet/)).toBeInTheDocument();
  });
});

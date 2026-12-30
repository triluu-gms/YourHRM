import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { meFixture } from '@/test/fixtures';
import { PeoplePermissions as P } from '../../permissions';
import type { AdvanceView, BatchView, ClaimView, PendingLine } from './api';
import { ExpenseClaimsPage } from './ExpenseClaimsPage';
import { ExpenseExportPage } from './ExpenseExportPage';
import { MyExpensesPage } from './MyExpensesPage';

const ADV = '018f0000-0000-7000-8000-0000000000c1';
const CLAIM = '018f0000-0000-7000-8000-0000000000c2';
const EMP = '018f0000-0000-7000-8000-0000000000c3';
const scope = [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' as const }];
const me = (...codes: string[]) => ({ ...meFixture, permissions: [...meFixture.permissions, ...codes.map((code) => ({ code, scopes: scope }))] });

const advance: AdvanceView = {
  id: ADV,
  advanceNo: 'TU-2026-00001',
  employmentId: EMP,
  employeeNo: 'NV0001',
  employeeName: 'Nguyễn Văn An',
  purpose: 'Trip to Da Nang',
  amount: 5000000,
  currencyCode: 'VND',
  settleByDate: '2026-12-01',
  deductionConsent: true,
  status: 'PAID',
  settledAmount: 0,
  returnedAmount: 0,
  openAmount: 5000000,
  overdue: true,
  version: 2,
};

const claim: ClaimView = {
  id: CLAIM,
  claimNo: 'CP-2026-00001',
  employmentId: EMP,
  employeeNo: 'NV0001',
  employeeName: 'Nguyễn Văn An',
  title: 'Da Nang trip expenses',
  currencyCode: 'VND',
  totalAmount: 3000000,
  advanceOffsetAmount: 0,
  payableAmount: 3000000,
  receivableAmount: 0,
  status: 'DRAFT',
  version: 0,
  lines: [],
};

describe('expense', () => {
  it('sends overdue advances to payroll deduction', async () => {
    let deducted = false;
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.EXPENSE_VIEW, P.EXPENSE_UPDATE))),
      http.get(`${API}/people/expense-claims`, () => HttpResponse.json([{ ...claim, status: 'APPROVED' }])),
      http.get(`${API}/people/cash-advances`, () => HttpResponse.json([advance])),
      http.post(`${API}/people/cash-advances/overdue/request-deductions`, () => {
        deducted = true;
        return HttpResponse.json([{ ...advance, status: 'DEDUCTION_REQUESTED' }]);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ExpenseClaimsPage />);
    expect(await screen.findByText('Da Nang trip expenses')).toBeInTheDocument();
    expect(await screen.findByText('TU-2026-00001')).toBeInTheDocument();
    expect(screen.getByText('Overdue')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Send overdue to payroll' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(deducted).toBe(true));
    expect(await screen.findByText('1 advance(s) sent to payroll deduction')).toBeInTheDocument();
  });

  it('hides HR actions without the update permission', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.EXPENSE_VIEW))),
      http.get(`${API}/people/expense-claims`, () => HttpResponse.json([])),
      http.get(`${API}/people/cash-advances`, () => HttpResponse.json([{ ...advance, status: 'APPROVED' }])),
    );
    await changeLanguage('en');
    renderPage(<ExpenseClaimsPage />);
    expect(await screen.findByText('TU-2026-00001')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Send overdue to payroll' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Record payment' })).not.toBeInTheDocument();
  });

  it('exports pending finance lines', async () => {
    const line: PendingLine = {
      lineId: '018f0000-0000-7000-8000-0000000000c4',
      claimNo: 'CP-2026-00001',
      employeeNo: 'NV0001',
      employeeName: 'Nguyễn Văn An',
      expenseDate: '2026-12-10',
      expenseTypeCode: 'HOTEL',
      glAccountCode: '6427',
      invoiceNo: '0000123',
      sellerTaxCode: '0101234567',
      reimbursedAmount: 1200000,
      currencyCode: 'VND',
    };
    const batch: BatchView = {
      id: '018f0000-0000-7000-8000-0000000000c5',
      batchNo: 'XK-2026-00001',
      lineCount: 1,
      totalAmount: 1200000,
      currencyCode: 'VND',
      exportedAt: '2026-12-23T03:00:00Z',
    };
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.EXPENSE_EXPORT))),
      http.get(`${API}/people/expense-exports/pending`, () => HttpResponse.json([line])),
      http.get(`${API}/people/expense-exports`, () => HttpResponse.json([])),
      http.post(`${API}/people/expense-exports`, () => HttpResponse.json(batch)),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ExpenseExportPage />);
    expect(await screen.findByText('0101234567')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Export file' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('Batch XK-2026-00001 created')).toBeInTheDocument();
  });

  it('submits my draft claim', async () => {
    let submitted: unknown = null;
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me())),
      http.get(`${API}/people/me/cash-advances`, () => HttpResponse.json([])),
      http.get(`${API}/people/me/expense-claims`, () => HttpResponse.json([claim])),
      http.get(`${API}/people/me/expense-types`, () => HttpResponse.json([])),
      http.get(`${API}/people/me/business-trips`, () => HttpResponse.json([])),
      http.post(`${API}/people/me/expense-claims/${CLAIM}/submit`, async ({ request }) => {
        submitted = await request.json();
        return HttpResponse.json({ ...claim, status: 'SUBMITTED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyExpensesPage />);
    expect(await screen.findByText('Da Nang trip expenses')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Submit' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(submitted).toEqual({ version: 0 }));
  });
});

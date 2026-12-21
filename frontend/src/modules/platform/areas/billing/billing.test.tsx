import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { PlatformRoles as R } from '../../menu';
import { OPERATOR_ID, operator, renderConsole, sessionHandler } from '../console/testing';
import { parseStatement, previousInvoice, totalDelta, type InvoiceRow, type Transfer } from './api';
import { seriesMatchesYear } from './SeriesPage';

const T1 = '018f0000-0000-7000-8000-0000000003a1';
const I1 = '018f0000-0000-7000-8000-0000000003b1';
const I0 = '018f0000-0000-7000-8000-0000000003b0';
const B = `${API}/platform/billing`;

const inv = (over: Partial<InvoiceRow>): InvoiceRow => ({
  tenantId: T1,
  id: I1,
  invoiceNo: 'INV-2026-12-0001',
  kind: 'REGULAR',
  periodFrom: '2026-11-01',
  periodTo: '2026-11-30',
  subtotal: 10000000,
  vat: 800000,
  total: 10800000,
  currency: 'VND',
  status: 'DRAFT',
  buyerName: 'Công ty An Phát',
  paidAmount: 0,
  adjustedAmount: 0,
  ...over,
});

const draft = inv({});
const october = inv({ id: I0, invoiceNo: 'INV-2026-11-0001', periodFrom: '2026-10-01', periodTo: '2026-10-31', total: 9000000, status: 'PAID', paidAmount: 9000000 });

beforeEach(async () => {
  await changeLanguage('en');
  server.use(http.get(`${API}/platform/tenants`, () => HttpResponse.json([])));
});

describe('helpers', () => {
  it('finds the previous regular invoice and the change of the total', () => {
    expect(previousInvoice(draft, [draft, october])?.id).toBe(I0);
    expect(totalDelta(draft, october)).toEqual({ amount: 1800000, percent: 20 });
    expect(totalDelta(draft, undefined)).toBeNull();
    expect(previousInvoice(october, [draft, october])).toBeUndefined();
  });

  it('reads pasted statement lines', () => {
    const r = parseStatement('FT1;2026-12-15;10.800.000;YHRM INV-1\n\nFT2\t2026-12-16\t500000\nbad line\nFT3;15/12/2026;1;x');
    expect(r.lines).toEqual([
      { bankTxnRef: 'FT1', valueDate: '2026-12-15', amount: 10800000, content: 'YHRM INV-1' },
      { bankTxnRef: 'FT2', valueDate: '2026-12-16', amount: 500000, content: null },
    ]);
    expect(r.bad).toEqual([4, 5]);
  });

  it('checks the series against the year like the backend', () => {
    expect(seriesMatchesYear('C26TAA', 2026)).toBe(true);
    expect(seriesMatchesYear('C25TAA', 2026)).toBe(false);
    expect(seriesMatchesYear('C2', 2026)).toBe(false);
  });
});

describe('InvoicesPage', () => {
  const handlers = () => [
    http.get(`${B}/invoices`, ({ request }) => {
      const status = new URL(request.url).searchParams.get('status');
      return HttpResponse.json(status ? [draft, october].filter((i) => i.status === status) : [draft, october]);
    }),
    http.get(`${B}/tenants/${T1}/invoices/${I1}`, () =>
      HttpResponse.json({
        invoice: draft,
        balance: 10800000,
        lines: [{ lineNo: 1, itemCode: 'module:pay', description: 'Payroll – 50 employees', quantity: 50, unitPrice: 200000, amount: 10000000, vatRate: 8 }],
      }),
    ),
  ];

  it('shows the change against the previous invoice and approves the draft', async () => {
    let issued = false;
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      ...handlers(),
      http.post(`${B}/tenants/${T1}/invoices/${I1}/issue`, () => {
        issued = true;
        return HttpResponse.json({ invoice: { ...draft, status: 'PENDING' }, balance: 10800000, lines: [] });
      }),
    );
    const user = userEvent.setup();
    renderConsole('/platform/billing/invoices');
    await user.click(await screen.findByText('INV-2026-12-0001'));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText(/previous invoice INV-2026-11-0001: \+1\.800\.000 \(\+20%\)/)).toBeInTheDocument();
    expect(await within(drawer).findByText('Payroll – 50 employees')).toBeInTheDocument();
    await user.click(within(drawer).getByRole('button', { name: /Approve and issue/ }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(issued).toBe(true));
    expect(await screen.findByText('Invoice approved; the e-invoice is being issued')).toBeInTheDocument();
  });

  it('explains why a draft being issued cannot be deleted', async () => {
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      ...handlers(),
      http.delete(`${B}/tenants/${T1}/invoices/${I1}`, () => problem(409, 'einvoice-pending', 'pending')),
    );
    const user = userEvent.setup();
    renderConsole('/platform/billing/invoices');
    await user.click(await screen.findByText('INV-2026-12-0001'));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('button', { name: /Delete draft/ }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText(/e-invoice is being issued: the invoice can no longer be deleted/)).toBeInTheDocument();
  });

  it('is read-only for platform ops', async () => {
    server.use(sessionHandler(operator([R.PLATFORM_OPS])), ...handlers());
    const user = userEvent.setup();
    renderConsole('/platform/billing/invoices');
    await user.click(await screen.findByText('INV-2026-12-0001'));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('Payroll – 50 employees')).toBeInTheDocument();
    expect(within(drawer).queryByRole('button', { name: /Approve and issue/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Send pending e-invoices/ })).not.toBeInTheDocument();
  });
});

describe('Issued invoice actions', () => {
  it('records a manual payment of the balance', async () => {
    const issued = inv({ status: 'ISSUED', einvoiceNo: '0000123', einvoiceSeries: 'C26TAA' });
    let body: unknown;
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      http.get(`${B}/invoices`, () => HttpResponse.json([issued])),
      http.get(`${B}/tenants/${T1}/invoices/${I1}`, () => HttpResponse.json({ invoice: issued, balance: 10800000, lines: [] })),
      http.post(`${B}/tenants/${T1}/invoices/${I1}/payments`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ id: 'p', invoiceId: I1, method: 'MANUAL', amount: 10800000, status: 'SUCCEEDED', createdAt: '2026-12-16T00:00:00Z' }, { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderConsole('/platform/billing/invoices');
    await user.click(await screen.findByText('INV-2026-12-0001'));
    const drawer = await screen.findByRole('dialog');
    await user.click(await within(drawer).findByRole('button', { name: 'Record a payment' }));
    const modal = (await screen.findAllByRole('dialog')).at(-1) as HTMLElement;
    await user.type(within(modal).getByLabelText('Reference'), 'UNC 0912');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ amount: 10800000, reference: 'UNC 0912' }));
  });

  it('runs the invoices of the period', async () => {
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      http.get(`${B}/invoices`, () => HttpResponse.json([])),
      http.post(`${B}/invoice-runs`, () => HttpResponse.json({ periodFrom: '2026-11-01', drafts: 3, skipped: 1, errors: [] })),
    );
    const user = userEvent.setup();
    renderConsole('/platform/billing/invoices');
    await user.click(await screen.findByRole('button', { name: /Run invoices/ }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('Invoice run: 3 drafts, 1 skipped, 0 errors')).toBeInTheDocument();
  });
});

describe('OwnershipPage', () => {
  const transfer = (over: Partial<Transfer>): Transfer => ({
    tenantId: T1,
    id: '018f0000-0000-7000-8000-0000000003c1',
    path: 'VENDOR_VERIFIED',
    status: 'PENDING_APPROVAL',
    toUserId: '018f0000-0000-7000-8000-0000000003d1',
    reason: 'Owner left the company',
    evidenceRef: 'Decision 12/QĐ-HĐQT',
    requestedByOperator: '018f0000-0000-7000-8000-0000000009f9',
    expiresAt: '2027-01-15T00:00:00Z',
    createdAt: '2026-12-16T01:00:00Z',
    ...over,
  });

  it('lets another operator approve a vendor-verified transfer', async () => {
    let approved = false;
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      http.get(`${B}/ownership-transfers`, () => HttpResponse.json([transfer({})])),
      http.post(`${B}/tenants/${T1}/ownership-transfers/:id/approve`, () => {
        approved = true;
        return HttpResponse.json(transfer({ status: 'COMPLETED' }));
      }),
    );
    const user = userEvent.setup();
    renderConsole('/platform/billing/ownership-transfers');
    expect(await screen.findByText('Decision 12/QĐ-HĐQT')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Approve' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(approved).toBe(true));
  });

  it('does not offer the approval to the operator who made the request', async () => {
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      http.get(`${B}/ownership-transfers`, () => HttpResponse.json([transfer({ requestedByOperator: OPERATOR_ID })])),
    );
    renderConsole('/platform/billing/ownership-transfers');
    expect(await screen.findByText('Waiting for another operator')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Approve' })).not.toBeInTheDocument();
  });
});

describe('TrialsPage', () => {
  it('rejects a sign-up held for review with a reason', async () => {
    let body: unknown;
    const S1 = '018f0000-0000-7000-8000-0000000003e1';
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      http.get(`${B}/signups`, () =>
        HttpResponse.json([
          { id: S1, email: 'ceo@anphat.vn', fullName: 'Lê Văn B', companyName: 'An Phát', taxCode: '0301234567', sampleData: false, status: 'REVIEW', duplicateReason: 'TAX_CODE_EXISTS', createdAt: '2026-12-16T01:00:00Z' },
        ]),
      ),
      http.post(`${B}/signups/${S1}/reject`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ signupId: S1, status: 'REJECTED' });
      }),
    );
    const user = userEvent.setup();
    renderConsole('/platform/billing/trials');
    expect(await screen.findByText('Tax code already a customer')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Reject' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Reason'), 'Existing customer, contact sales');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Existing customer, contact sales' }));
  });
});

describe('CataloguePage', () => {
  it('creates a non-stackable promotion code', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      http.get(`${B}/catalogue/plans`, () => HttpResponse.json([])),
      http.get(`${B}/catalogue/promo-codes`, () => HttpResponse.json([])),
      http.post(`${B}/catalogue/promo-codes`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...body, id: 'p1', active: true, redemptions: 0 }, { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderConsole('/platform/billing/catalogue');
    await user.click(await screen.findByRole('tab', { name: 'Promotion codes' }));
    await user.click(await screen.findByRole('button', { name: /New promotion code/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Code'), 'tet2027');
    await user.type(within(drawer).getByLabelText('Discount value'), '10');
    await user.type(within(drawer).getByLabelText('Valid from'), '01/01/2027{enter}');
    await user.click(within(drawer).getByLabelText('Stackable'));
    await user.click(within(drawer).getByRole('button', { name: /Save|Submit|OK/ }));
    await waitFor(() => expect(body).toMatchObject({ code: 'TET2027', discountType: 'PERCENT', discountValue: 10, validFrom: '2027-01-01', stackable: false }));
  });
});

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { USER_ID } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { today } from '@/shared/format';
import type * as Auth from '@/shared/auth';
import type { Me } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { meSaas } from '../golive/testSupport';
import { daysUntil, type InvoiceRow, type Preview, type SubscriptionView, type Transfer } from './api';
import { SubscriptionPage, reductionKey } from './SubscriptionPage';
import { InvoicesPage, browser } from './InvoicesPage';
import { OwnershipPage } from './OwnershipPage';
import { SignupPage, TAX_CODE, VN_PHONE } from './SignupPage';
import { UsagePage } from './UsagePage';

const assign = vi.fn();
vi.mock('@/shared/auth', async (importOriginal) => ({
  ...(await importOriginal<typeof Auth>()),
  reauthenticate: (...args: unknown[]) => assign(...args),
}));

const asMe = (me: Me) => http.get(`${API}/core/me`, () => HttpResponse.json(me));
const B = `${API}/saas/billing`;
const PV1 = '018f0000-0000-7000-8000-0000000004a1';
const PV2 = '018f0000-0000-7000-8000-0000000004a2';
const INV = '018f0000-0000-7000-8000-0000000004b1';
const addDays = (n: number) => {
  const d = new Date(`${today()}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + n);
  return d.toISOString().substring(0, 10);
};

const subscription: SubscriptionView = {
  tenantId: 't',
  current: { id: 's', planVersionId: PV1, planCode: 'PRO', planVersion: 1, billingCycle: 'MONTHLY', startDate: '2026-01-01', committedSeats: 50, status: 'ACTIVE' },
  scheduled: null,
  plans: [
    { planVersionId: PV1, planCode: 'PRO', nameVi: 'Chuyên nghiệp', nameEn: 'Professional', version: 1, modules: ['core', 'hr', 'pay'], current: true },
    { planVersionId: PV2, planCode: 'TA', nameVi: 'Chấm công', nameEn: 'Attendance', version: 1, modules: ['core', 'hr', 'att'], current: false },
  ],
  promotions: [],
};

const noBanners = () => [http.get(`${B}/trial`, () => new HttpResponse(null, { status: 200 })), http.get(`${B}/overdue`, () => new HttpResponse(null, { status: 200 }))];

beforeEach(async () => {
  assign.mockReset();
  sessionStorage.clear();
  server.use(asMe(meSaas(P.BILLING_VIEW, P.BILLING_UPDATE, P.OWNERSHIP_TRANSFER)));
  await changeLanguage('en');
});

afterEach(() => vi.restoreAllMocks());

describe('helpers', () => {
  it('reads dates, reductions and the sign-up formats', () => {
    expect(daysUntil('2026-12-20', '2026-12-16')).toBe(4);
    expect(daysUntil('2026-12-10', '2026-12-16')).toBe(-6);
    expect(reductionKey('module.pay')).toEqual({ key: 'reduction.module', item: 'pay' });
    expect(reductionKey('limit.employees')).toEqual({ key: 'reduction.limit', item: 'employees' });
    expect(reductionKey('feature.payroll.gl')).toEqual({ key: 'reduction.feature', item: 'feature.payroll.gl' });
    expect(TAX_CODE.test('0301234567')).toBe(true);
    expect(TAX_CODE.test('0301234567-001')).toBe(true);
    expect(TAX_CODE.test('03012345')).toBe(false);
    expect(VN_PHONE.test('0912345678')).toBe(true);
    expect(VN_PHONE.test('+84912345678')).toBe(true);
    expect(VN_PHONE.test('12345')).toBe(false);
  });
});

describe('SubscriptionPage', () => {
  it('previews a mixed change with what is removed at the period end, then confirms it', async () => {
    const preview: Preview = {
      mode: 'MIXED',
      effectiveDate: '2026-12-16',
      fromPlan: 'PRO',
      toPlan: 'TA',
      toCycle: 'MONTHLY',
      proratedDifference: 1200000,
      monthlyBefore: 10000000,
      monthlyAfter: 9000000,
      reductions: ['module.pay'],
      reductionsEffectiveDate: '2026-12-31',
    };
    let changed: unknown;
    server.use(
      ...noBanners(),
      http.get(`${B}/subscription`, () => HttpResponse.json(subscription)),
      http.post(`${B}/plan-change/preview`, () => HttpResponse.json(preview)),
      http.post(`${B}/plan-change`, async ({ request }) => {
        changed = await request.json();
        return HttpResponse.json(preview);
      }),
    );
    const user = userEvent.setup();
    renderPage(<SubscriptionPage />);
    expect(await screen.findByText('PRO v1')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Preview the change' }));
    const modal = await screen.findByRole('dialog');
    expect(within(modal).getByRole('button', { name: 'Confirm the change' })).toBeDisabled();
    await user.click(within(modal).getByRole('button', { name: 'Preview the price' }));
    expect(await within(modal).findByText(/Mixed change: the additions apply today/)).toBeInTheDocument();
    expect(within(modal).getByText('Module pay is removed')).toBeInTheDocument();
    expect(within(modal).getByText('Removed from 31/12/2026 (read-only afterwards):')).toBeInTheDocument();
    await user.click(within(modal).getByRole('button', { name: 'Confirm the change' }));
    await waitFor(() => expect(changed).toEqual({ planVersionId: PV2, billingCycle: 'MONTHLY', committedSeats: 50 }));
  });

  it('shows the trial days and deletes the sample data', async () => {
    let deleted = false;
    const trial = { tenantId: 't', trialEndsOn: addDays(5), sampleStatus: 'LOADED' };
    server.use(
      http.get(`${B}/trial`, () => HttpResponse.json(trial)),
      http.get(`${B}/overdue`, () => new HttpResponse(null, { status: 200 })),
      http.get(`${B}/subscription`, () => HttpResponse.json({ ...subscription, current: { ...subscription.current, status: 'TRIAL' } })),
      http.delete(`${B}/trial/sample-data`, () => {
        deleted = true;
        return HttpResponse.json({ ...trial, sampleStatus: 'REMOVED' });
      }),
    );
    const user = userEvent.setup();
    renderPage(<SubscriptionPage />);
    expect(await screen.findByText(/5 days left in your trial/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Delete the sample data' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(deleted).toBe(true));
  });

  it('shows the overdue banner and hides the changes without the update permission', async () => {
    server.use(
      asMe(meSaas(P.BILLING_VIEW)),
      http.get(`${B}/trial`, () => new HttpResponse(null, { status: 200 })),
      http.get(`${B}/overdue`, () => HttpResponse.json({ invoiceNo: 'INV-1', dueDate: '2026-11-15', daysOverdue: 31, balance: 5000000, level: 'READ_ONLY' })),
      http.get(`${B}/subscription`, () => HttpResponse.json(subscription)),
    );
    renderPage(<SubscriptionPage />);
    expect(await screen.findByText(/Invoice INV-1 is 31 days overdue \(5\.000\.000 VND\): the account is read-only/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Preview the change' })).not.toBeInTheDocument();
  });
});

describe('InvoicesPage', () => {
  const invoice: InvoiceRow = {
    id: INV,
    invoiceNo: 'INV-2026-12-0007',
    kind: 'REGULAR',
    periodFrom: '2026-11-01',
    periodTo: '2026-11-30',
    subtotal: 1000000,
    vat: 80000,
    total: 1080000,
    status: 'ISSUED',
    dueDate: '2026-12-15',
    paidAmount: 0,
    adjustedAmount: 0,
  };

  it('pays an issued invoice through the gateway', async () => {
    const go = vi.spyOn(browser, 'go').mockImplementation(() => undefined);
    server.use(
      ...noBanners(),
      http.get(`${B}/invoices`, () => HttpResponse.json([invoice, { ...invoice, id: 'x', invoiceNo: 'INV-PAID', status: 'PAID', paidAmount: 1080000 }])),
      http.post(`${B}/invoices/${INV}/payments`, () => HttpResponse.json({ id: 'p', invoiceId: INV, method: 'ONLINE', amount: 1080000, status: 'PENDING', checkoutUrl: 'https://pay.example/checkout/1', createdAt: '2026-12-16T00:00:00Z' })),
    );
    const user = userEvent.setup();
    renderPage(<InvoicesPage />);
    expect(await screen.findByText('INV-PAID')).toBeInTheDocument();
    const buttons = screen.getAllByRole('button', { name: 'Pay' });
    expect(buttons).toHaveLength(1);
    await user.click(buttons[0] as HTMLElement);
    await waitFor(() => expect(go).toHaveBeenCalledWith('https://pay.example/checkout/1'));
  });

  it('shows the credit balance', async () => {
    server.use(
      ...noBanners(),
      http.get(`${B}/invoices`, () => HttpResponse.json([])),
      http.get(`${B}/credits`, () =>
        HttpResponse.json({ balance: 250000, entries: [{ id: 'c', entryType: 'CREDIT', source: 'OVERPAYMENT', amount: 250000, invoiceNo: 'INV-1', createdAt: '2026-12-01T00:00:00Z' }] }),
      ),
    );
    const user = userEvent.setup();
    renderPage(<InvoicesPage />);
    await user.click(await screen.findByRole('tab', { name: 'Credit balance' }));
    expect(await screen.findByText('Overpayment')).toBeInTheDocument();
    expect(screen.getAllByText('250.000').length).toBeGreaterThan(0);
  });
});

describe('UsagePage', () => {
  it('shows the billable employees of the month', async () => {
    server.use(
      http.get(`${B}/usage`, () =>
        HttpResponse.json({ tenantId: 't', month: '2026-12-01', frozen: false, metrics: [{ metric: 'BILLABLE_PERSON', gauge: true, total: 120, peak: 42, byModule: { hr: 42, pay: 40 } }] }),
      ),
    );
    renderPage(<UsagePage />);
    expect(await screen.findByText('Billable employees')).toBeInTheDocument();
    expect(screen.getByText('hr: 42, pay: 40')).toBeInTheDocument();
  });
});

describe('OwnershipPage', () => {
  const offer: Transfer = {
    tenantId: 't',
    id: '018f0000-0000-7000-8000-0000000004c1',
    path: 'OWNER_INITIATED',
    status: 'PENDING_ACCEPTANCE',
    toUserId: USER_ID,
    reason: 'New director',
    expiresAt: '2026-12-23T00:00:00Z',
    createdAt: '2026-12-16T00:00:00Z',
  };

  it('asks for step-up before accepting, then finishes after the round trip', async () => {
    let calls = 0;
    server.use(
      asMe(meSaas()),
      http.get(`${API}/saas/ownership-transfers`, () => HttpResponse.json([offer])),
      http.post(`${API}/saas/ownership-transfers/${offer.id}/accept`, () => {
        calls++;
        return calls === 1 ? problem(403, 'step-up-required', 'step up') : HttpResponse.json({ ...offer, status: 'COMPLETED' });
      }),
    );
    const user = userEvent.setup();
    const first = renderPage(<OwnershipPage />);
    await user.click(await screen.findByRole('button', { name: 'Accept' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith('/saas/ownership-transfers', { acr: 'step-up' }));
    expect(sessionStorage.getItem('yhrm.ownership.pending')).toContain(offer.id);
    expect(screen.queryByRole('button', { name: 'Transfer the ownership' })).not.toBeInTheDocument();
    first.unmount();
    // back from the identity provider: the page finishes the acceptance by itself
    renderPage(<OwnershipPage />);
    await waitFor(() => expect(calls).toBe(2));
    expect(sessionStorage.getItem('yhrm.ownership.pending')).toBeNull();
  });

  it('lets the owner offer the ownership to an active user', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/saas/ownership-transfers`, () => HttpResponse.json([])),
      http.get(`${API}/core/users`, () => HttpResponse.json({ items: [{ id: 'u2', login: 'giamdoc', displayName: 'Trần Thị C', status: 'ACTIVE' }] })),
      http.post(`${API}/saas/ownership-transfers`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...offer, toUserId: 'u2' }, { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<OwnershipPage />);
    await user.click(await screen.findByLabelText('New owner'));
    await user.click(await screen.findByText('Trần Thị C'));
    await user.type(screen.getByLabelText('Reason'), 'Handover to the new director');
    await user.click(screen.getByRole('button', { name: 'Send the offer' }));
    await waitFor(() => expect(body).toEqual({ toUserAccountId: 'u2', reason: 'Handover to the new director' }));
  });
});

describe('SignupPage', () => {
  it('signs up, confirms the e-mail and the phone codes, and ends provisioned', async () => {
    const id = '018f0000-0000-7000-8000-0000000004d1';
    let started: Record<string, unknown> | undefined;
    const verified: unknown[] = [];
    server.use(
      http.post(`${API}/public/signup`, async ({ request }) => {
        started = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ signupId: id, status: 'PENDING_OTP', otpExpiresAt: '2026-12-16T01:00:00Z' }, { status: 201 });
      }),
      http.post(`${API}/public/signup/${id}/verify`, async ({ request }) => {
        verified.push(await request.json());
        return HttpResponse.json(verified.length === 1 ? { signupId: id, status: 'PENDING_PHONE_OTP' } : { signupId: id, status: 'PROVISIONED', tenantSlug: 'an-phat' });
      }),
    );
    const user = userEvent.setup();
    renderPage(<SignupPage />, { path: '/signup' });
    await user.type(await screen.findByLabelText('Company name'), 'Công ty An Phát');
    await user.type(screen.getByLabelText('Tax code (MST)'), '0301234567');
    await user.type(screen.getByLabelText('Company address'), 'Q1, HCM');
    await user.type(screen.getByLabelText('Your full name'), 'Lê Văn B');
    await user.type(screen.getByLabelText('Work e-mail'), 'ceo@anphat.vn');
    await user.type(screen.getByLabelText('Mobile phone'), '0912345678');
    await user.click(screen.getByRole('button', { name: 'Create my trial' }));
    expect(await screen.findByText('Accept the terms to continue')).toBeInTheDocument();
    await user.click(screen.getByLabelText(/I accept the terms/));
    await user.click(screen.getByRole('button', { name: 'Create my trial' }));
    expect(await screen.findByText(/code we sent to your e-mail/)).toBeInTheDocument();
    expect(started).toMatchObject({ companyName: 'Công ty An Phát', taxCode: '0301234567', email: 'ceo@anphat.vn', phone: '0912345678', sampleData: true, locale: 'en-US' });
    await user.type(screen.getByLabelText('Code'), '123456');
    await user.click(screen.getByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText(/code we sent to your phone/)).toBeInTheDocument();
    await user.type(screen.getByLabelText('Code'), '654321');
    await user.click(await screen.findByRole('button', { name: /Confirm/ }));
    expect(await screen.findByText('Your trial account is ready')).toBeInTheDocument();
    expect(verified).toEqual([
      { code: '123456', address: 'Q1, HCM' },
      { code: '654321', address: 'Q1, HCM' },
    ]);
  });

  it('shows a wrong code', async () => {
    const id = '018f0000-0000-7000-8000-0000000004d2';
    server.use(
      http.post(`${API}/public/signup`, () => HttpResponse.json({ signupId: id, status: 'PENDING_OTP' }, { status: 201 })),
      http.post(`${API}/public/signup/${id}/verify`, () => problem(422, 'invalid-otp', 'wrong')),
    );
    const user = userEvent.setup();
    renderPage(<SignupPage />, { path: '/signup' });
    await user.type(await screen.findByLabelText('Company name'), 'X');
    await user.type(screen.getByLabelText('Tax code (MST)'), '0301234567');
    await user.type(screen.getByLabelText('Your full name'), 'Y');
    await user.type(screen.getByLabelText('Work e-mail'), 'y@x.vn');
    await user.click(screen.getByLabelText(/I accept the terms/));
    await user.click(screen.getByRole('button', { name: 'Create my trial' }));
    await user.type(await screen.findByLabelText('Code'), '000000');
    await user.click(screen.getByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText(/The code is wrong/)).toBeInTheDocument();
  });
});

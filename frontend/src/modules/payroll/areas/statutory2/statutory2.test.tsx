import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { Certificate } from '../pit/api';
import type { CertificateSignState, PitRetroReport, PitRetroSettings, PriorIncome, SiDebtReport, SiRetroAdjustment } from './api';
import { SiRetroPage } from './SiRetroPage';
import { SiDebtPage } from './SiDebtPage';
import { PriorIncomePage } from './PriorIncomePage';
import { PitRetroPage } from './PitRetroPage';
import { PitSignPage } from './PitSignPage';

const LE = '018f0000-0000-7000-8000-000000000ea1';
const E1 = '018f0000-0000-7000-8000-000000000eb1';
const A1 = '018f0000-0000-7000-8000-000000000ec1';
const C1 = '018f0000-0000-7000-8000-000000000ed1';
const S1 = '018f0000-0000-7000-8000-000000000ee1';

const lookups = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { shortName: 'Cty A' } }])),
  http.get(`${API}/people/employees`, () =>
    HttpResponse.json({ items: [{ employmentId: E1, employeeNo: 'NV001', fullName: 'Nguyễn Văn A', status: 'ACTIVE' }], total: 1 }),
  ),
];

describe('SiRetroPage (BR-PAY-048)', () => {
  const adj: SiRetroAdjustment = {
    id: A1,
    legalEntityId: LE,
    employmentId: E1,
    employeeNo: 'NV001',
    fullName: 'Nguyễn Văn A',
    originMonth: '2026-08-01',
    insuranceType: 'SI',
    cause: 'LATE_INCREASE',
    oldBasis: 10000000,
    newBasis: 12000000,
    eeDelta: 160000,
    erDelta: 350000,
    lateDays: 92,
    interestAmount: 4500,
    status: 'DETECTED',
    version: 1,
  };

  it('lists the adjustments with interest and dismisses one with a reason', async () => {
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/si-retro-adjustments`, () => HttpResponse.json([adj])),
      http.get(`${API}/payroll/si-retro-adjustments/summary`, () =>
        HttpResponse.json({ legalEntityId: LE, declarationMonth: '2026-12-01', adjustments: 1, eeDelta: 160000, erDelta: 350000, interest: 4500 }),
      ),
      http.post(`${API}/payroll/si-retro-adjustments/${A1}/dismiss`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...adj, status: 'DISMISSED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<SiRetroPage />);
    expect(await screen.findByText('Late increase')).toBeInTheDocument();
    expect(screen.getByText('08/2026')).toBeInTheDocument();
    expect(screen.getByText('Detected')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Dismiss' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByRole('textbox'), 'Đã đóng bổ sung');
    await user.click(within(modal).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Đã đóng bổ sung', version: 1 }));
  });

  it('hides the actions without the permission', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.SI_VIEW))),
      http.get(`${API}/payroll/si-retro-adjustments`, () => HttpResponse.json([adj])),
      http.get(`${API}/payroll/si-retro-adjustments/summary`, () => HttpResponse.json(null)),
    );
    await changeLanguage('en');
    renderPage(<SiRetroPage />);
    expect(await screen.findByText('Late increase')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Dismiss' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Detect' })).not.toBeInTheDocument();
  });
});

describe('SiDebtPage (BR-PAY-049)', () => {
  it('shows the liabilities of the year in Vietnamese', async () => {
    const report: SiDebtReport = {
      legalEntityId: LE,
      fromMonth: '2026-01-01',
      toMonth: '2026-12-01',
      asOf: '2026-12-23',
      months: [
        { month: '2026-11-01', payableEmployee: 1000000, payableEmployer: 2000000, payable: 3000000, paid: 1000000, outstanding: 2000000, dueDate: '2026-11-30', lateDays: 23, interest: 1500, retroInterest: 0, employeeArrears: 0, status: 'PARTIAL' },
      ],
      payable: 3000000,
      paid: 1000000,
      outstanding: 2000000,
      interest: 1500,
      retroInterest: 0,
      employeeArrears: 0,
      notes: [],
    };
    server.use(
      ...lookups,
      http.get(`${API}/payroll/si-debts/report`, () => HttpResponse.json(report)),
      http.get(`${API}/payroll/si-debts/payments`, () => HttpResponse.json([])),
      http.get(`${API}/payroll/si-debts/employees`, () => HttpResponse.json([])),
    );
    await changeLanguage('vi');
    renderPage(<SiDebtPage />);
    expect(await screen.findByText('Nộp một phần')).toBeInTheDocument();
    expect(screen.getByText('11/2026')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Ghi nhận nộp tiền/ })).toBeInTheDocument();
  });
});

describe('PriorIncomePage (BR-PAY-063)', () => {
  it('lists the prior income and cancels one', async () => {
    const income: PriorIncome = {
      id: A1,
      legalEntityId: LE,
      employmentId: E1,
      employeeNo: 'NV001',
      fullName: 'Nguyễn Văn A',
      taxYear: 2026,
      sourceKind: 'EXTERNAL',
      sourceEmployerName: 'Cty B',
      sourceEmployerMst: '0101234567',
      fromMonth: '2026-01-01',
      toMonth: '2026-06-01',
      taxable: 120000000,
      insurance: 12600000,
      otherDeductions: 0,
      pitWithheld: 3000000,
      status: 'ACTIVE',
      version: 0,
    };
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pit/prior-income`, () => HttpResponse.json([income])),
      http.post(`${API}/payroll/pit/prior-income/${A1}/cancel`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...income, status: 'CANCELLED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PriorIncomePage />);
    expect(await screen.findByText('Cty B (0101234567)')).toBeInTheDocument();
    expect(screen.getByText('01/2026 – 06/2026')).toBeInTheDocument();
    expect(screen.getByText('Other employer')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Cancel' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByRole('textbox'), 'Nhập trùng');
    await user.click(within(modal).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Nhập trùng', version: 0 }));
  });
});

describe('PitRetroPage (BR-PAY-064)', () => {
  const settings: PitRetroSettings = {
    legalEntityId: LE,
    currentMode: 'ORIGIN_MONTH',
    asOfMonth: '2026-12-01',
    history: [{ id: S1, legalEntityId: LE, mode: 'ORIGIN_MONTH', effectiveFrom: '2026-07-01', note: 'Theo tư vấn' }],
  };
  const report: PitRetroReport = {
    legalEntityId: LE,
    fromMonth: '2026-01-01',
    toMonth: '2026-12-01',
    rows: [
      { id: A1, runId: A1, runStatus: 'APPROVED', employmentId: E1, employeeNo: 'NV001', fullName: 'Nguyễn Văn A', originMonth: '2026-07-01', paymentMonth: '2026-09-01', residency: 'RESIDENT', baseTaxable: 20000000, taxableDelta: 2000000, originalTax: 440000, recalculatedTax: 640000, taxDelta: 200000 },
    ],
    taxableDelta: 2000000,
    taxDelta: 200000,
  };

  it('shows the mode in force, the history and the recalculations, and changes the mode from a month', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pit/retro/settings`, () => HttpResponse.json(settings)),
      http.get(`${API}/payroll/pit/retro/recalculations`, () => HttpResponse.json(report)),
      http.post(`${API}/payroll/pit/retro/settings`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(settings);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PitRetroPage />);
    expect(await screen.findByText('Theo tư vấn')).toBeInTheDocument();
    expect(screen.getAllByText('Recalculated in the origin month').length).toBeGreaterThan(0);
    expect(await screen.findByText('NV001 Nguyễn Văn A')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Change from a month/ }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toMatchObject({ legalEntityId: LE, mode: 'ORIGIN_MONTH', note: null }));
    expect(String(body?.effectiveFrom)).toMatch(/^\d{4}-\d{2}-01$/);
  });

  it('shows only the recalculations without the configure permission', async () => {
    let asked = false;
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.PIT_VIEW))),
      http.get(`${API}/payroll/pit/retro/settings`, () => {
        asked = true;
        return HttpResponse.json(settings);
      }),
      http.get(`${API}/payroll/pit/retro/recalculations`, () => HttpResponse.json(report)),
    );
    await changeLanguage('en');
    renderPage(<PitRetroPage />);
    expect(await screen.findByText('NV001 Nguyễn Văn A')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Change from a month/ })).not.toBeInTheDocument();
    expect(asked).toBe(false);
  });
});

describe('PitSignPage (BR-PAY-059 P2)', () => {
  const cert: Certificate = {
    id: C1,
    seriesId: S1,
    templateCode: 'CTT56',
    symbol: 'AB/2026/E',
    certNo: 1,
    number: '0000001',
    legalEntityId: LE,
    issueDate: '2026-12-20',
    recipientKind: 'EMPLOYEE',
    employmentId: E1,
    employeeNo: 'NV001',
    recipientName: 'Nguyễn Văn A',
    taxYear: 2026,
    fromMonth: '2026-01-01',
    toMonth: '2026-12-01',
    signatureStatus: 'UNSIGNED',
    status: 'ISSUED',
    version: 0,
  };
  const signed: CertificateSignState = {
    certificateId: C1,
    number: 'AB/2026/E 0000001',
    certificateStatus: 'ISSUED',
    signatureStatus: 'SIGNED',
    signerAvailable: true,
    gatewayAvailable: true,
    signatures: [{ id: S1, certificateId: C1, status: 'SIGNED', provider: 'FAKE', xmlSha256: 'a', signedSha256: 'b', createdAt: '2026-12-23T08:00:00Z', signerSubject: 'CN=FAKE' }],
    transmissions: [],
  };

  it('signs an issued certificate, then offers to send it', async () => {
    let signedNow = false;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pit/sign/certificates`, () => HttpResponse.json([{ ...cert, signatureStatus: signedNow ? 'SIGNED' : 'UNSIGNED' }])),
      http.get(`${API}/payroll/pit/sign`, () =>
        HttpResponse.json({ legalEntityId: LE, signerAvailable: true, gatewayAvailable: true, rows: signedNow ? [{ certificateId: C1, signStatus: 'SIGNED' }] : [] }),
      ),
      http.post(`${API}/payroll/pit/sign/certificates/${C1}`, () => {
        signedNow = true;
        return HttpResponse.json(signed);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PitSignPage />);
    expect(await screen.findByText('AB/2026/E 0000001')).toBeInTheDocument();
    expect(screen.getByText('Unsigned')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Sign' }));
    expect(await screen.findByRole('button', { name: 'Send' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Sign' })).not.toBeInTheDocument();
  });

  it('sends the CANCEL of the replaced certificate before the replacement and says so (PAY-P2-22)', async () => {
    const R1 = '018f0000-0000-7000-8000-000000000ef1';
    const replaced: Certificate = { ...cert, status: 'REPLACED', signatureStatus: 'SIGNED' };
    const replacement: Certificate = { ...cert, id: R1, certNo: 2, number: '0000002', signatureStatus: 'SIGNED', replacesId: C1 };
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pit/sign/certificates`, () => HttpResponse.json([replaced, replacement])),
      http.get(`${API}/payroll/pit/sign`, () =>
        HttpResponse.json({
          legalEntityId: LE,
          signerAvailable: true,
          gatewayAvailable: true,
          rows: [
            { certificateId: C1, signStatus: 'SIGNED', transmissionKind: 'ISSUE', transmissionStatus: 'ACCEPTED' },
            { certificateId: R1, signStatus: 'SIGNED' },
          ],
        }),
      ),
      http.post(`${API}/payroll/pit/sign/certificates/${R1}/transmit`, () =>
        HttpResponse.json({ ...signed, certificateId: R1, notes: ['replaced-cancel: AB/2026/E 0000001 SENT'] }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PitSignPage />);
    expect(await screen.findByText('AB/2026/E 0000002')).toBeInTheDocument();
    const buttons = screen.getAllByRole('button', { name: 'Send' });
    expect(buttons).toHaveLength(2);
    await user.click(buttons[1] as HTMLElement);
    expect(await screen.findByText('The cancel notice of the replaced certificate was sent before the replacement.')).toBeInTheDocument();
  });

  it('signs and sends every certificate of the legal entity and year in one batch (P2C)', async () => {
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pit/sign/certificates`, () => HttpResponse.json([cert])),
      http.get(`${API}/payroll/pit/sign`, () => HttpResponse.json({ legalEntityId: LE, signerAvailable: true, gatewayAvailable: true, rows: [] })),
      http.post(`${API}/payroll/pit/sign/batch`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({
          legalEntityId: LE,
          taxYear: 2026,
          certificates: 2,
          remaining: 0,
          counts: { 'sign.done': 1, 'transmit.done': 1, 'sign.failed': 1 },
          items: [
            { certificateId: C1, number: 'AB/2026/E 0000001', action: 'sign', outcome: 'SIGNED' },
            { certificateId: S1, number: 'AB/2026/E 0000002', action: 'sign', outcome: 'ERROR', error: 'sod-conflict' },
          ],
        });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PitSignPage />);
    expect(await screen.findByText('AB/2026/E 0000001')).toBeInTheDocument();
    await user.click(screen.getByTestId('pit-sign-batch'));
    await user.click(await screen.findByRole('button', { name: 'OK' }));
    await waitFor(() => expect(body).toBeDefined());
    expect(await screen.findByText('2 certificates: 1 signed, 1 sent, 0 refreshed, 1 failed')).toBeInTheDocument();
    expect(screen.getByText(/AB\/2026\/E 0000002 \(sign: sod-conflict\)/)).toBeInTheDocument();
    expect(body).toMatchObject({ legalEntityId: LE, actions: ['refresh', 'sign', 'transmit'] });
  });

  it('lists the certificates with the view permission only and warns when the issuer signs (PAY-P2-23)', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.PIT_SIGN, P.PIT_VIEW))),
      http.get(`${API}/payroll/pit/sign/certificates`, () => HttpResponse.json([cert])),
      http.get(`${API}/payroll/pit/sign`, () => HttpResponse.json({ legalEntityId: LE, signerAvailable: true, gatewayAvailable: true, rows: [] })),
      http.post(`${API}/payroll/pit/sign/certificates/${C1}`, () =>
        HttpResponse.json({ ...signed, signatures: [{ ...signed.signatures[0], sodWarning: 'PAY_PIT_ISSUE_SIGN' }] }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PitSignPage />);
    expect(await screen.findByText('AB/2026/E 0000001')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Sign' }));
    expect(await screen.findByText(/you signed a certificate you issued yourself \(rule PAY_PIT_ISSUE_SIGN\)/)).toBeInTheDocument();
  });

  it('warns when no signing service is configured and hides actions without the permission', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.PIT_DECLARATION, P.PIT_VIEW))),
      http.get(`${API}/payroll/pit/sign/certificates`, () => HttpResponse.json([cert])),
      http.get(`${API}/payroll/pit/sign`, () => HttpResponse.json({ legalEntityId: LE, signerAvailable: false, gatewayAvailable: false, rows: [] })),
    );
    await changeLanguage('vi');
    renderPage(<PitSignPage />);
    expect(await screen.findByText(/Chưa cấu hình dịch vụ ký số/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Ký số' })).not.toBeInTheDocument();
  });
});

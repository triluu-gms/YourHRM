import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { C12Reconciliation, SiDeclaration, SiMonth } from './api';
import { SiHistoryPage } from './SiHistoryPage';
import { SiDeclarationsPage } from './SiDeclarationsPage';

const LE = '018f0000-0000-7000-8000-0000000009a1';
const E1 = '018f0000-0000-7000-8000-0000000009b1';
const R1 = '018f0000-0000-7000-8000-0000000009c1';
const D1 = '018f0000-0000-7000-8000-0000000009d1';

const row: SiMonth = {
  id: R1,
  version: 2,
  employmentId: E1,
  legalEntityId: LE,
  siUnitCode: 'TA0001A',
  contributionMonth: '2026-10-01',
  insuranceType: 'SI',
  source: 'RUN',
  status: 'CONTRIBUTE',
  exemptionReasonCode: null,
  basisAmount: 10000000,
  eeRate: 0.08,
  erRate: 0.175,
  eeAmount: 800000,
  erAmount: 1750000,
};

const lookups = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { shortName: 'Cty A' } }])),
  http.get(`${API}/people/employees`, () =>
    HttpResponse.json({ items: [{ employmentId: E1, employeeNo: 'NV001', fullName: 'Nguyễn Văn A', status: 'ACTIVE' }], total: 1 }),
  ),
];

async function pickOption(title: string, user: ReturnType<typeof userEvent.setup>) {
  const option = await waitFor(() => {
    const el = document.querySelector(`.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`);
    expect(el).not.toBeNull();
    return el as HTMLElement;
  });
  await user.click(option);
}

describe('SiHistoryPage', () => {
  const handlers = [
    ...lookups,
    http.get(`${API}/payroll/si-contributions`, () => HttpResponse.json([row])),
    http.get(`${API}/payroll/si-contributions/years`, () => HttpResponse.json({ personId: 'p', asOf: '2026-12-05', siMonths: 30, uiMonths: 28, siYears: 2.5 })),
  ];

  it('shows the history and years of an employee and adjusts a row', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...handlers,
      http.post(`${API}/payroll/si-contributions/${R1}/adjustments`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...row, source: 'ADJUSTMENT' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<SiHistoryPage />);
    expect(await screen.findByText(/Pick an employee/)).toBeInTheDocument();
    await user.click(screen.getByRole('combobox', { name: 'Employee' }));
    await pickOption('NV001 – Nguyễn Văn A', user);
    expect(await screen.findByText('10/2026')).toBeInTheDocument();
    expect(screen.getByText('Social insurance')).toBeInTheDocument();
    expect(await screen.findByText('30')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Adjust' }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toEqual({ status: 'CONTRIBUTE', exemptionReasonCode: null, basisAmount: 10000000, eeAmount: null, erAmount: null, version: 2 }),
    );
  });

  it('hides the adjust action without the update permission', async () => {
    server.use(...handlers, http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.SI_VIEW))));
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<SiHistoryPage />);
    await user.click(await screen.findByRole('combobox', { name: 'Employee' }));
    await pickOption('NV001 – Nguyễn Văn A', user);
    expect(await screen.findByText('10/2026')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Adjust' })).not.toBeInTheDocument();
  });
});

describe('SiDeclarationsPage', () => {
  const declaration: SiDeclaration = {
    id: D1,
    legalEntityId: LE,
    siUnitCode: 'TA0001A',
    month: '2026-12-01',
    formCode: 'D02_LT',
    formVersion: '2024',
    seqNo: 1,
    status: 'GENERATED',
    lineCount: 1,
    exportedAt: null,
    lines: [],
    notes: [],
  };

  it('lists the declarations of the month and generates one for the first legal entity', async () => {
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/si-declarations`, () => HttpResponse.json([declaration])),
      http.post(`${API}/payroll/si-declarations/generate`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(declaration);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<SiDeclarationsPage />);
    expect(await screen.findByText('D02-LT (contribution changes)')).toBeInTheDocument();
    expect(screen.getByText('Generated')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Generate/ }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('button', { name: 'Generate' }));
    await waitFor(() => expect(body).toMatchObject({ legalEntityId: LE, formCode: 'D02_LT' }));
    expect((body as { month: string }).month).toMatch(/^\d{4}-\d{2}-01$/);
  });

  it('shows a D02-LT line with a translated change and the insurance types in statutory order (FE-BUG-034)', async () => {
    const withLine: SiDeclaration = {
      ...declaration,
      lines: [
        {
          lineNo: 1,
          employmentId: E1,
          employeeNo: 'NV00020',
          fullName: 'Phạm Kiểm Thử',
          changeType: 'INCREASE',
          planCode: 'TM',
          fromMonth: '2026-11-01',
          toMonth: null,
          oldBasis: null,
          newBasis: 46800000,
          insuranceTypes: ['HI', 'OA_OD', 'SI', 'UI'],
          reasonCode: 'HIRE',
        },
      ],
    };
    server.use(
      ...lookups,
      http.get(`${API}/payroll/si-declarations`, () => HttpResponse.json([withLine])),
      http.get(`${API}/payroll/si-declarations/${D1}`, () => HttpResponse.json(withLine)),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<SiDeclarationsPage />);
    await user.click(await screen.findByRole('button', { name: 'Xem' }));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('Tăng (Tăng mới)')).toBeInTheDocument();
    expect(within(drawer).getByText('BHXH, BHYT, BHTN, TNLĐ-BNN')).toBeInTheDocument();
    expect(within(drawer).queryByText('INCREASE')).not.toBeInTheDocument();
  });

  it('reconciles the month with the C12-TS notice', async () => {
    const c12: C12Reconciliation = {
      legalEntityId: LE,
      month: '2026-12-01',
      source: 'LEDGER',
      funds: [{ fund: 'SI', payroll: 2550000, notice: 2500000, difference: 50000, result: 'AMOUNT_DIFFERS' }],
      employees: [],
      reconciledAt: null,
      notes: [],
    };
    server.use(...lookups, http.get(`${API}/payroll/si-declarations`, () => HttpResponse.json([])), http.get(`${API}/payroll/si-declarations/c12`, () => HttpResponse.json(c12)));
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<SiDeclarationsPage />);
    await user.click(await screen.findByRole('tab', { name: 'C12-TS reconciliation' }));
    expect(await screen.findByText('Amount differs')).toBeInTheDocument();
    expect(screen.getByText('From posted contributions')).toBeInTheDocument();
  });
});

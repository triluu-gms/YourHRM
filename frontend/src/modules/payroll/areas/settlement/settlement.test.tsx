import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { Settlement } from './api';
import { SettlementsPage } from './SettlementsPage';
import { SettlementDetailPage } from './SettlementDetailPage';

const LE = '018f0000-0000-7000-8000-000000000ca1';
const S1 = '018f0000-0000-7000-8000-000000000cb1';
const E1 = '018f0000-0000-7000-8000-000000000cc1';
const G1 = '018f0000-0000-7000-8000-000000000cd1';
const year = new Date().getFullYear();

const settlement: Settlement = {
  id: S1,
  employmentId: E1,
  personId: 'p1',
  legalEntityId: LE,
  employeeNo: 'NV042',
  terminationDate: '2026-11-30',
  lastWorkingDate: '2026-11-30',
  reasonCode: 'RESIGN',
  initiatedBy: 'EMPLOYEE',
  deadlineDate: '2026-12-18',
  overdue: false,
  status: 'OPEN',
  runId: null,
  items: [
    { code: 'LEAVE_PAYOUT', kind: 'EARNING', amount: 2000000, source: 'LEAVE' },
    { code: 'TRAINING_REFUND', kind: 'DEDUCTION', amount: 500000, source: 'MANUAL', note: 'Khóa học' },
  ],
  serviceMonths: 30,
  severanceAmount: 15000000,
  severanceKind: 'SEVERANCE',
  version: 2,
};

const lookups = [http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { shortName: 'Cty A' } }]))];

async function pickOption(title: string, user: ReturnType<typeof userEvent.setup>) {
  const option = await waitFor(() => {
    const el = document.querySelector(`.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`);
    expect(el).not.toBeNull();
    return el as HTMLElement;
  });
  await user.click(option);
}

describe('SettlementsPage', () => {
  it('lists the settlements with their deadline and overdue flag', async () => {
    server.use(...lookups, http.get(`${API}/payroll/final-settlements`, () => HttpResponse.json([{ ...settlement, overdue: true }])));
    await changeLanguage('en');
    renderPage(<SettlementsPage />);
    expect(await screen.findByText('NV042')).toBeInTheDocument();
    expect(screen.getByText('18/12/2026')).toBeInTheDocument();
    expect(screen.getByText('Overdue')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Open settlement/ })).toBeInTheDocument();
  });
});

describe('SettlementDetailPage', () => {
  const detail = [...lookups, http.get(`${API}/payroll/final-settlements/${S1}`, () => HttpResponse.json(settlement))];

  it('replaces the entered items and keeps the computed ones out of the request', async () => {
    let body: unknown;
    server.use(
      ...detail,
      http.put(`${API}/payroll/final-settlements/${S1}/items`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(settlement);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<SettlementDetailPage settlementId={S1} />);
    expect(await screen.findByText('Unused leave payout')).toBeInTheDocument();
    expect(screen.getByText('Training cost refund')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Edit entered items' }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ items: [{ code: 'TRAINING_REFUND', amount: 500000, note: 'Khóa học' }] }));
  });

  it('creates the FINAL_SETTLEMENT run of the settlement', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...detail,
      http.get(`${API}/payroll/pay-groups`, () => HttpResponse.json([{ id: G1, code: 'VP_HN', nameVi: 'Văn phòng HN', nameEn: 'Hanoi office', legalEntityId: LE, status: 'ACTIVE' }])),
      http.get(`${API}/payroll/pay-groups/${G1}/calendars`, () =>
        HttpResponse.json([
          {
            calendarYear: year,
            status: 'PUBLISHED',
            version: 1,
            periods: [{ id: 'per11', periodMonth: `${year}-11-01`, periodStart: `${year}-11-01`, periodEnd: `${year}-11-30`, payDate: `${year}-12-05`, status: 'OPEN' }],
          },
        ]),
      ),
      http.post(`${API}/payroll/runs`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ id: 'run-new' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<SettlementDetailPage settlementId={S1} />);
    await user.click(await screen.findByRole('button', { name: 'Create settlement run' }));
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByText('Final settlement')).toBeInTheDocument();
    await user.click(within(drawer).getByLabelText('Pay group'));
    await pickOption('VP_HN – Hanoi office', user);
    await user.click(within(drawer).getByLabelText('Pay period'));
    await pickOption(`11/${year} (01/11/${year} – 30/11/${year})`, user);
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toMatchObject({ runType: 'FINAL_SETTLEMENT', finalSettlementId: S1, payGroupId: G1, payPeriodId: 'per11' }));
  });

  it('shows the settlement read-only without the update permissions', async () => {
    server.use(...detail, http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.SETTLEMENT_VIEW))));
    await changeLanguage('en');
    renderPage(<SettlementDetailPage settlementId={S1} />);
    expect(await screen.findByText('Unused leave payout')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Edit entered items' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Create settlement run' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Severance' })).not.toBeInTheDocument();
  });
});

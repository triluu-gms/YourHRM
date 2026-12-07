import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { InputBatch, VariableInput } from './api';
import { InputsPage } from './InputsPage';

const G1 = '018f0000-0000-7000-8000-0000000005a1';
const PER = '018f0000-0000-7000-8000-0000000005b1';
const E1 = '018f0000-0000-7000-8000-0000000005c1';
const year = new Date().getFullYear();
const month = String(new Date().getMonth() + 1).padStart(2, '0');
const lastDay = new Date(year, new Date().getMonth() + 1, 0).getDate();

const input: VariableInput = {
  id: 'i1',
  batchId: 'b1',
  employmentId: E1,
  employeeNo: 'NV001',
  fullName: 'Nguyễn Văn A',
  componentCode: 'BONUS_KPI',
  componentName: 'Thưởng KPI',
  qty: null,
  rate: null,
  amount: 2000000,
  value: 2000000,
  effectiveDate: null,
  targetRunType: 'REGULAR',
  sourceType: 'MANUAL',
  status: 'ACTIVE',
  version: 1,
};

const batch: InputBatch = {
  id: 'b1',
  payPeriodId: PER,
  source: 'MANUAL',
  importJobId: null,
  rowCount: 1,
  status: 'APPLIED',
  appliedAt: '2026-11-20T03:00:00Z',
  rolledBackAt: null,
  version: 0,
  rows: [input],
};

const base = [
  http.get(`${API}/payroll/pay-groups`, () => HttpResponse.json([{ id: G1, code: 'VP_HN', nameVi: 'Văn phòng HN', legalEntityId: 'le', status: 'ACTIVE' }])),
  http.get(`${API}/payroll/pay-groups/${G1}/calendars`, () =>
    HttpResponse.json([
      {
        calendarYear: year,
        status: 'PUBLISHED',
        version: 1,
        periods: [
          { id: PER, periodMonth: `${year}-${month}-01`, periodStart: `${year}-${month}-01`, periodEnd: `${year}-${month}-${lastDay}`, payDate: `${year}-${month}-${lastDay}`, status: 'OPEN' },
        ],
      },
    ]),
  ),
  http.get(`${API}/payroll/components`, () => HttpResponse.json([{ id: 'c1', code: 'BONUS_KPI', nameVi: 'Thưởng KPI', type: 'EARNING', status: 'ACTIVE' }])),
  http.get(`${API}/people/employees`, () =>
    HttpResponse.json({ items: [{ employmentId: E1, employeeNo: 'NV001', fullName: 'Nguyễn Văn A' }], total: 1, page: 0, size: 20 }),
  ),
];

describe('InputsPage', () => {
  it('opens on the current period and lists its active inputs with a total', async () => {
    let url: URL | undefined;
    server.use(
      ...base,
      http.get(`${API}/payroll/pay-periods/${PER}/inputs`, ({ request }) => {
        url = new URL(request.url);
        return HttpResponse.json([input, { ...input, id: 'i2', qty: 2, rate: 500000, amount: null, value: 1000000 }]);
      }),
    );
    await changeLanguage('en');
    renderPage(<InputsPage />);
    expect((await screen.findAllByText('Nguyễn Văn A')).length).toBeGreaterThan(0);
    expect(url?.searchParams.get('status')).toBe('ACTIVE');
    expect(screen.getByText('2 rows')).toBeInTheDocument();
    expect(screen.getByText(/3[.,]000[.,]000/)).toBeInTheDocument();
  });

  it('cancels an input with its version and shows a refused rollback', async () => {
    let cancelled: string | null = null;
    server.use(
      ...base,
      http.get(`${API}/payroll/pay-periods/${PER}/inputs`, () => HttpResponse.json([input])),
      http.get(`${API}/payroll/pay-periods/${PER}/input-batches`, () => HttpResponse.json([batch])),
      http.delete(`${API}/payroll/inputs/i1`, ({ request }) => {
        cancelled = new URL(request.url).searchParams.get('version');
        return new HttpResponse(null, { status: 204 });
      }),
      http.post(`${API}/payroll/input-batches/b1/rollback`, () => problem(409, 'inputs-locked')),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<InputsPage />);
    await user.click(await screen.findByRole('button', { name: 'Cancel' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(cancelled).toBe('1'));

    await user.click(screen.getByRole('tab', { name: 'Batches' }));
    await user.click(await screen.findByRole('button', { name: 'Roll back' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText(/inputs are locked/)).toBeInTheDocument();
  });

  it('enters a batch of manual inputs', async () => {
    let body: { rows: Record<string, unknown>[] } | undefined;
    server.use(
      ...base,
      http.get(`${API}/payroll/pay-periods/${PER}/inputs`, () => HttpResponse.json([])),
      http.post(`${API}/payroll/pay-periods/${PER}/inputs`, async ({ request }) => {
        body = (await request.json()) as { rows: Record<string, unknown>[] };
        return HttpResponse.json(batch, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<InputsPage />);
    const enter = await screen.findByRole('button', { name: /Enter inputs/ });
    await waitFor(() => expect(enter).toBeEnabled());
    await user.click(enter);
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    expect(await within(drawer).findByText('Enter an amount or a quantity.')).toBeInTheDocument();

    await user.click(within(drawer).getByRole('combobox', { name: 'Employee' }));
    await pickOption('NV001 – Nguyễn Văn A', user);
    await user.click(within(drawer).getByRole('combobox', { name: 'Pay component' }));
    await pickOption('BONUS_KPI – Thưởng KPI', user);
    await user.type(within(drawer).getByLabelText('Amount'), '1500000');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body?.rows).toEqual([
        { employmentId: E1, componentCode: 'BONUS_KPI', qty: null, rate: null, amount: 1500000, effectiveDate: null, targetRunType: 'REGULAR', sourceType: 'MANUAL' },
      ]),
    );
  });

  it('is read-only without the update permission', async () => {
    server.use(
      ...base,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.INPUT_VIEW))),
      http.get(`${API}/payroll/pay-periods/${PER}/inputs`, () => HttpResponse.json([input])),
    );
    await changeLanguage('en');
    renderPage(<InputsPage />);
    expect((await screen.findAllByText('Nguyễn Văn A')).length).toBeGreaterThan(0);
    expect(screen.queryByRole('button', { name: /Enter inputs/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cancel' })).not.toBeInTheDocument();
  });
});

async function pickOption(title: string, user: ReturnType<typeof userEvent.setup>) {
  const option = await waitFor(() => {
    const el = document.querySelector(`.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`);
    expect(el).not.toBeNull();
    return el as HTMLElement;
  });
  await user.click(option);
}

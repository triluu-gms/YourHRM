import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { PaymentMethod } from './api';
import { PaymentMethodsPage } from './PaymentMethodsPage';

const LE = '018f0000-0000-7000-8000-000000000da1';
const E1 = '018f0000-0000-7000-8000-000000000db1';

const cashAll: PaymentMethod = {
  id: 'm1',
  employmentId: E1,
  legalEntityId: LE,
  method: 'CASH',
  validFrom: '2026-01-01',
  reason: 'No bank account',
  status: 'ACTIVE',
  employeeNo: 'NV001',
  fullName: 'Nguyễn Văn A',
  version: 0,
};

const lookups = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { shortName: 'Cty A' } }])),
  http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [{ employmentId: E1, employeeNo: 'NV001', fullName: 'Nguyễn Văn A', status: 'ACTIVE' }], total: 1 })),
];

async function pickOption(title: string, user: ReturnType<typeof userEvent.setup>) {
  const option = await waitFor(() => {
    const el = document.querySelector(`.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`);
    expect(el).not.toBeNull();
    return el as HTMLElement;
  });
  await user.click(option);
}

describe('PaymentMethodsPage', () => {
  it('lists the cash payment methods and adds a mixed one with a cash percentage', async () => {
    let body: Record<string, unknown> | undefined;
    let ended: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/payment-methods`, () => HttpResponse.json([cashAll])),
      http.post(`${API}/payroll/payment-methods`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...cashAll, id: 'm2', method: 'MIXED', cashType: 'PERCENT', cashValue: 10 }, { status: 201 });
      }),
      http.post(`${API}/payroll/payment-methods/m1/end`, async ({ request }) => {
        ended = await request.json();
        return HttpResponse.json({ ...cashAll, status: 'CANCELLED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PaymentMethodsPage />);
    expect(await screen.findByText('All in cash')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Cancel' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(ended).toEqual({ validTo: null, version: 0 }));

    await user.click(screen.getByRole('button', { name: /Add payment method/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText('Employee'));
    await pickOption('NV001 – Nguyễn Văn A', user);
    await user.click(within(drawer).getByLabelText('Part in cash, the rest by transfer'));
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    expect(await within(drawer).findByText('Enter the cash part')).toBeInTheDocument();
    await user.type(within(drawer).getByLabelText('Cash part'), '10');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toMatchObject({ employmentId: E1, method: 'MIXED', cashType: 'PERCENT', cashValue: 10, validTo: null, reason: null }));
  }, 30_000);
});

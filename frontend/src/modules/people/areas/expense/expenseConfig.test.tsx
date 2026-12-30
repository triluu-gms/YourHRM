import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { meFixture } from '@/test/fixtures';
import { PeoplePermissions as P } from '../../permissions';
import type { ExpenseLimitView, ExpenseTypeConfig } from './api';
import { ExpenseConfigPage } from './ExpenseConfigPage';

const TYPE = '018f0000-0000-7000-8000-0000000000b1';
const LIMIT = '018f0000-0000-7000-8000-0000000000b2';
const scope = [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' as const }];
const me = (...codes: string[]) => ({ ...meFixture, permissions: [...meFixture.permissions, ...codes.map((code) => ({ code, scopes: scope }))] });

const type: ExpenseTypeConfig = {
  id: TYPE,
  code: 'HOTEL',
  name: 'Khách sạn',
  category: 'ACCOMMODATION',
  receiptRequired: true,
  vatInvoiceRequired: true,
  taxable: false,
  reimbursementRoute: 'FINANCE_EXPORT',
  glAccountCode: '6427',
  businessTripRequired: true,
  active: true,
  version: 2,
};

const limit: ExpenseLimitView = {
  id: LIMIT,
  expenseTypeId: TYPE,
  expenseTypeCode: 'HOTEL',
  tripScope: 'DOMESTIC',
  basis: 'PER_DAY',
  limitAmount: 1500000,
  currencyCode: 'VND',
  enforcement: 'BLOCK',
  validFrom: '2026-01-01',
  version: 0,
};

function mock(perms: string[]) {
  server.use(
    http.get(`${API}/core/me`, () => HttpResponse.json(me(...perms))),
    http.get(`${API}/people/expense-types`, () => HttpResponse.json([type])),
    http.get(`${API}/people/expense-limits`, () => HttpResponse.json([limit])),
    http.get(`${API}/core/legal-entities`, () => HttpResponse.json([])),
    http.get(`${API}/core/grade-structures`, () => HttpResponse.json([])),
  );
}

describe('ExpenseConfigPage', () => {
  it('creates an expense type reimbursed through payroll', async () => {
    let body: unknown;
    mock([P.EXPENSE_VIEW, P.EXPENSE_CONFIG]);
    server.use(
      http.post(`${API}/people/expense-types`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...type, id: 'x' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ExpenseConfigPage />);
    expect(await screen.findByText('Khách sạn')).toBeInTheDocument();
    expect(screen.getByText('Accommodation')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'New expense type' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Code'), 'phone');
    await user.type(within(drawer).getByLabelText('Name'), 'Cước điện thoại');
    await user.click(within(drawer).getByRole('combobox', { name: 'Reimbursement route' }));
    await user.click(await screen.findByTitle('Through payroll'));
    await user.type(await within(drawer).findByLabelText('Pay component code'), 'PHONE_ALW');
    await user.click(within(drawer).getByLabelText('Taxable (PIT)'));
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toMatchObject({
        code: 'PHONE',
        name: 'Cước điện thoại',
        category: 'OTHER',
        reimbursementRoute: 'PAYROLL',
        payComponentCode: 'PHONE_ALW',
        taxable: true,
        receiptRequired: true,
        active: true,
      }),
    );
  });

  it('edits a type with its version and keeps the code', async () => {
    let body: unknown;
    mock([P.EXPENSE_VIEW, P.EXPENSE_CONFIG]);
    server.use(
      http.put(`${API}/people/expense-types/${TYPE}`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...type, version: 3 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ExpenseConfigPage />);
    await user.click(await screen.findByRole('button', { name: 'Edit HOTEL' }));
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByLabelText('Code')).toBeDisabled();
    await user.click(within(drawer).getByLabelText('Active'));
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toMatchObject({ code: 'HOTEL', active: false, glAccountCode: '6427', version: 2 }));
  });

  it('creates and deletes policy limits', async () => {
    let created: unknown;
    let deleted = false;
    mock([P.EXPENSE_VIEW, P.EXPENSE_CONFIG]);
    server.use(
      http.post(`${API}/people/expense-limits`, async ({ request }) => {
        created = await request.json();
        return HttpResponse.json(limit, { status: 201 });
      }),
      http.delete(`${API}/people/expense-limits/${LIMIT}`, () => {
        deleted = true;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ExpenseConfigPage />);
    await user.click(await screen.findByRole('tab', { name: 'Policy limits' }));
    expect(await screen.findByText('Block')).toBeInTheDocument();
    expect(screen.getByText('Per day')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'New limit' }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('combobox', { name: 'Expense type' }));
    await user.click(await screen.findByTitle('HOTEL – Khách sạn'));
    await user.type(within(drawer).getByLabelText('Limit'), '800000');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(created).toMatchObject({
        expenseTypeId: TYPE,
        legalEntityId: null,
        gradeId: null,
        tripScope: 'ANY',
        basis: 'PER_ITEM',
        limitAmount: 800000,
        currencyCode: 'VND',
        enforcement: 'WARN',
        validTo: null,
      }),
    );

    await user.click(screen.getByRole('button', { name: 'Delete' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(deleted).toBe(true));
  });

  it('is read only without hr.expense.config', async () => {
    mock([P.EXPENSE_VIEW]);
    server.use(http.get(`${API}/core/me`, () => HttpResponse.json(me(P.EXPENSE_VIEW))));
    await changeLanguage('en');
    renderPage(<ExpenseConfigPage />);
    expect(await screen.findByText('Khách sạn')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'New expense type' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Edit HOTEL' })).not.toBeInTheDocument();
  });
});

import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { ComponentVersion, HistoryEntry, PayComponent } from './api';
import { ComponentsPage } from './ComponentsPage';
import { ComponentDetailPage } from './ComponentDetailPage';

const C1 = '018f0000-0000-7000-8000-0000000001a1';
const V1 = '018f0000-0000-7000-8000-0000000001b1';
const V2 = '018f0000-0000-7000-8000-0000000001b2';

const meal: PayComponent = {
  id: C1,
  code: 'MEAL',
  nameVi: 'Phụ cấp ăn ca',
  nameEn: 'Meal allowance',
  type: 'ALLOWANCE',
  contractAllowance: true,
  system: false,
  status: 'ACTIVE',
  version: 2,
};

const flags: ComponentVersion['flags'] = {
  pitTreatment: 'PARTIAL_EXEMPT',
  pitCapParamKey: 'PIT.EXEMPT.MEAL_MONTHLY',
  pitCapAmount: null,
  pitCapPeriod: 'MONTH',
  siBasis: false,
  tuBasis: true,
  prorated: false,
  grossNetScope: 'BOTH',
  netGuaranteed: false,
  thirteenthMonthBasis: false,
  leavePayBasis: false,
  severanceBasis: false,
  otRateBasis: false,
};

const active: ComponentVersion = {
  id: V1,
  componentId: C1,
  validFrom: '2026-01-01',
  validTo: null,
  calcMethod: 'FIXED',
  defaultAmount: 730000,
  currencyCode: 'VND',
  roundingMode: 'HALF_UP',
  roundingUnit: 1,
  displayOrder: 10,
  showOnPayslip: true,
  flags,
  status: 'ACTIVE',
  version: 1,
};

const draft: ComponentVersion = { ...active, id: V2, validFrom: '2027-01-01', defaultAmount: 800000, status: 'DRAFT', version: 0 };

const entry = (v: ComponentVersion, extra: Partial<HistoryEntry> = {}): HistoryEntry => ({
  version: v,
  createdAt: '2026-11-01T02:00:00Z',
  updatedAt: '2026-11-01T02:00:00Z',
  inUse: false,
  usedBy: [],
  ...extra,
});

describe('ComponentsPage', () => {
  it('lists the components and creates one', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      http.get(`${API}/payroll/components`, () => HttpResponse.json([meal])),
      http.post(`${API}/payroll/components`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...meal, id: 'new', code: 'PHONE' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ComponentsPage />);
    expect(await screen.findByText('MEAL')).toBeInTheDocument();
    expect(screen.getByText('Meal allowance')).toBeInTheDocument();
    expect(screen.getByText('Allowance')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /New component/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Code'), 'phone');
    await user.type(within(drawer).getByLabelText('Name (VI)'), 'Phụ cấp điện thoại');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toEqual({
        code: 'PHONE',
        nameVi: 'Phụ cấp điện thoại',
        nameEn: null,
        type: 'ALLOWANCE',
        contractAllowance: false,
        status: null,
        version: null,
      }),
    );
  });

  it('rejects a code that does not match the pattern', async () => {
    server.use(http.get(`${API}/payroll/components`, () => HttpResponse.json([])));
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ComponentsPage />);
    await user.click(await screen.findByRole('button', { name: /New component/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Code'), '1x');
    await user.type(within(drawer).getByLabelText('Name (VI)'), 'Sai');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    expect(await within(drawer).findByText(/Upper-case letters, digits and underscores/)).toBeInTheDocument();
  });

  it('hides the create and preset actions without the update permission', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.COMPONENT_VIEW))),
      http.get(`${API}/payroll/components`, () => HttpResponse.json([meal])),
    );
    await changeLanguage('en');
    renderPage(<ComponentsPage />);
    expect(await screen.findByText('MEAL')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New component/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /exempt allowance presets/ })).not.toBeInTheDocument();
  });
});

describe('ComponentDetailPage', () => {
  const handlers = (history: HistoryEntry[]) => [
    http.get(`${API}/payroll/components/${C1}`, () => HttpResponse.json(meal)),
    http.get(`${API}/payroll/components/${C1}/versions/history`, () => HttpResponse.json(history)),
  ];

  it('shows the versions with their flags and activates a draft, ending the open-ended version', async () => {
    let body: unknown;
    server.use(
      ...handlers([entry(active, { successorId: null }), entry(draft, { endsOnActivation: V1 })]),
      http.post(`${API}/payroll/components/${C1}/versions/${V2}/activate`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ activated: { ...draft, status: 'ACTIVE', version: 1 }, ended: { ...active, validTo: '2027-01-01' } });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ComponentDetailPage componentId={C1} />);
    expect(await screen.findByText('01/01/2027 – open-ended')).toBeInTheDocument();
    expect(screen.getAllByText('Exempt up to a cap (PIT.EXEMPT.MEAL_MONTHLY / Month)')).toHaveLength(2);
    expect(screen.getAllByText('Trade union')).toHaveLength(2);

    await user.click(screen.getByRole('button', { name: 'Activate' }));
    const modal = await screen.findByRole('dialog');
    expect(within(modal).getByRole('checkbox')).toBeChecked();
    await user.click(within(modal).getByRole('button', { name: 'Activate' }));
    await waitFor(() => expect(body).toEqual({ version: 0, closeOpenEnded: true }));
  });

  it('shows a translated problem when activation is refused', async () => {
    server.use(
      ...handlers([entry(draft)]),
      http.post(`${API}/payroll/components/${C1}/versions/${V2}/activate`, () => problem(409, 'stale-version')),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ComponentDetailPage componentId={C1} />);
    await user.click(await screen.findByRole('button', { name: 'Activate' }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('button', { name: 'Activate' }));
    expect(await within(modal).findByText(/changed by someone else|người khác/)).toBeInTheDocument();
  });

  it('previews the PIT split of an amount', async () => {
    let url: URL | undefined;
    server.use(
      ...handlers([entry(active)]),
      http.get(`${API}/payroll/components/${C1}/pit-split`, ({ request }) => {
        url = new URL(request.url);
        return HttpResponse.json({
          componentId: C1,
          componentCode: 'MEAL',
          versionId: V1,
          versionStatus: 'ACTIVE',
          periodDate: '2026-11-10',
          pitTreatment: 'PARTIAL_EXEMPT',
          cap: 730000,
          capPeriod: 'MONTH',
          amount: 1000000,
          exempt: 730000,
          taxable: 270000,
        });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ComponentDetailPage componentId={C1} />);
    await user.click(await screen.findByRole('tab', { name: 'PIT split preview' }));
    await user.type(screen.getByLabelText('Amount'), '1000000');
    await user.click(screen.getByRole('button', { name: 'Preview' }));
    await waitFor(() => expect(url?.searchParams.get('amount')).toBe('1000000'));
    expect(await screen.findByText('Exempt')).toBeInTheDocument();
    expect(screen.getByText('Taxable')).toBeInTheDocument();
  });

  it('hides version actions for a read-only user', async () => {
    server.use(...handlers([entry(active), entry(draft)]), http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.COMPONENT_VIEW))));
    await changeLanguage('en');
    renderPage(<ComponentDetailPage componentId={C1} />);
    expect(await screen.findByText('01/01/2027 – open-ended')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Activate' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New version/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Edit/ })).not.toBeInTheDocument();
  });

  it('locks the PIT / SI flags of the system ADVANCE_PAY component (PAY-P2-27)', async () => {
    const advance: PayComponent = { ...meal, code: 'ADVANCE_PAY', nameVi: 'Chi tạm ứng lương', type: 'EARNING', system: true };
    server.use(
      http.get(`${API}/payroll/components/${C1}`, () => HttpResponse.json(advance)),
      http.get(`${API}/payroll/components/${C1}/versions/history`, () => HttpResponse.json([])),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ComponentDetailPage componentId={C1} />);
    await user.click(await screen.findByRole('button', { name: /New version/ }));
    expect(await screen.findByText(/flags of this system component are fixed/)).toBeInTheDocument();
    expect(screen.getByRole('checkbox', { name: 'In the social insurance salary' })).toBeDisabled();
    expect(screen.getByRole('checkbox', { name: 'In the trade union fund basis' })).toBeDisabled();
    expect(screen.getByRole('checkbox', { name: /13th/ })).toBeEnabled();
  });
});

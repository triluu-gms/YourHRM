import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { PlatformRoles as R } from '../../menu';
import type {
  Activation,
  BillingParty,
  Run,
  TenantCommercialView,
  TenantEntry,
  TenantView,
  UsageReport,
} from './api';
import { allowedTargets } from './api';
import { usageCsv } from './tenants/UsageTab';
import { operator, renderConsole, sessionHandler } from './testing';

const T1 = '018f0000-0000-7000-8000-0000000001a1';
const RUN = '018f0000-0000-7000-8000-0000000001b1';
const PLAN = '018f0000-0000-7000-8000-0000000001c1';

const entry: TenantEntry = {
  id: T1,
  slug: 'acme',
  name: 'Acme Việt Nam',
  state: 'ACTIVE',
  tier: 'SHARED',
  createdAt: '2026-11-01T02:00:00Z',
  activatedAt: '2026-11-01T02:05:00Z',
  modules: ['core', 'hr', 'pay'],
  planCode: 'STANDARD',
  usageMonth: '2026-11-01',
  legalEntities: 2,
  billablePersons: '153',
  openSupportGrants: 1,
};

const view = (extra: Partial<TenantView['tenant']> = {}): TenantView => ({
  tenant: {
    id: T1,
    slug: 'acme',
    name: 'Acme Việt Nam',
    state: 'ACTIVE',
    suspensionMode: null,
    tier: 'SHARED',
    defaultLocale: 'vi-VN',
    timeZone: 'Asia/Ho_Chi_Minh',
    createdAt: '2026-11-01T02:00:00Z',
    ...extra,
  },
  transitions: [
    {
      id: 'tr1',
      fromState: null,
      toState: 'PROVISIONING',
      reason: 'provisioning',
      actorType: 'OPERATOR',
      occurredAt: '2026-11-01T02:00:00Z',
    },
    {
      id: 'tr2',
      fromState: 'PROVISIONING',
      toState: 'ACTIVE',
      reason: 'provisioned',
      actorType: 'OPERATOR',
      occurredAt: '2026-11-01T02:05:00Z',
    },
  ],
});

const commercialView = (extra: Partial<TenantCommercialView> = {}): TenantCommercialView => ({
  tenant: { id: T1, slug: 'acme', name: 'Acme Việt Nam', state: 'ACTIVE' },
  subscriptions: [
    {
      id: 's1',
      planVersionId: PLAN,
      planCode: 'STANDARD',
      planVersion: 1,
      billingCycle: 'MONTHLY',
      startDate: '2026-11-01',
      endDate: null,
      committedSeats: 100,
      status: 'ACTIVE',
    },
  ],
  entitlements: [
    {
      id: 'e1',
      featureKey: 'baseline.people.master',
      enabled: true,
      source: 'BASELINE',
      validFrom: '2026-11-01',
    },
    { id: 'e2', featureKey: 'module.rec', enabled: true, source: 'OVERRIDE', validFrom: '2026-11-01' },
  ],
  modules: [
    { id: 'm1', subscriptionId: 's1', itemCode: 'core', quantityBasis: 'PEPM', startDate: '2026-11-01' },
    {
      id: 'm2',
      subscriptionId: 's1',
      itemCode: 'pay',
      quantityBasis: 'PEPM',
      startDate: '2026-11-01',
      priceOverrideAmount: 30000,
      currencyCode: 'VND',
      committedSeats: 100,
    },
  ],
  ...extra,
});

const run = (extra: Partial<Run> = {}): Run => ({
  tenantId: T1,
  id: RUN,
  status: 'SUCCEEDED',
  request: { name: 'Acme Việt Nam', slug: 'acme' },
  steps: [
    'TENANT',
    'IDENTITY',
    'REFERENCE_DATA',
    'LEGAL_ENTITY',
    'OWNER_ACCOUNT',
    'LEGAL_PACK',
    'ENTITLEMENTS',
    'ACTIVATION',
  ].map((step) => ({
    step,
    status: 'DONE',
    startedAt: '2026-12-01T02:00:00Z',
    finishedAt: '2026-12-01T02:00:05Z',
  })),
  startedAt: '2026-12-01T02:00:00Z',
  finishedAt: '2026-12-01T02:01:10Z',
  durationMs: 70000,
  ...extra,
});

const tenantHandlers = () => [
  http.get(`${API}/platform/tenants/${T1}`, () => HttpResponse.json(view())),
  http.get(`${API}/platform/tenants/${T1}/provisioning-runs`, () => HttpResponse.json([run()])),
];

describe('tenant state machine (client side)', () => {
  it('offers only valid next states', () => {
    expect(allowedTargets('ACTIVE')).toEqual(['SUSPENDED_READ_ONLY', 'SUSPENDED_LOCKED', 'TERMINATING']);
    expect(allowedTargets('SUSPENDED', 'READ_ONLY')).toEqual(['ACTIVE', 'SUSPENDED_LOCKED', 'TERMINATING']);
    expect(allowedTargets('TERMINATED')).toEqual([]);
  });
});

describe('TenantCataloguePage', () => {
  it('lists tenants with state, modules and billable persons, and filters by state', async () => {
    const seen: string[] = [];
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      http.get(`${API}/platform/console/tenants`, ({ request }) => {
        seen.push(new URL(request.url).search);
        return HttpResponse.json([entry]);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/tenants');
    expect(await screen.findByRole('link', { name: 'Acme Việt Nam' })).toHaveAttribute(
      'href',
      `/platform/tenants/${T1}`,
    );
    expect(screen.getByText('Payroll')).toBeInTheDocument();
    expect(screen.getByText('153')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Provision a tenant/ })).toBeInTheDocument();
    await user.click(screen.getByRole('combobox', { name: 'State' }));
    await user.click(await screen.findByTitle('Suspended'));
    await waitFor(() => expect(seen.at(-1)).toBe('?state=SUSPENDED'));
  });

  it('hides provisioning and the tenant link from a support agent', async () => {
    server.use(
      sessionHandler(operator([R.SUPPORT_AGENT])),
      http.get(`${API}/platform/console/tenants`, () => HttpResponse.json([entry])),
    );
    await changeLanguage('en');
    renderConsole('/platform/tenants');
    expect(await screen.findByText('Acme Việt Nam')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Acme Việt Nam' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Provision a tenant/ })).not.toBeInTheDocument();
  });
});

describe('ProvisionTenantPage', () => {
  async function fillWizard(user: ReturnType<typeof userEvent.setup>) {
    const next = () => user.click(screen.getByRole('button', { name: 'Next' }));
    await user.type(await screen.findByLabelText('Tenant name'), 'Acme Việt Nam');
    await user.type(screen.getByLabelText('Slug (tenant code)'), 'acme');
    await next();
    await user.type(await screen.findByLabelText('Buyer tax code'), '0101234567');
    await user.type(screen.getByLabelText('Buyer name'), 'Công ty Acme');
    await user.type(screen.getByLabelText('Buyer address'), '1 Tràng Tiền, Hà Nội');
    await next();
    await user.type(await screen.findByLabelText('Legal entity code'), 'ACME');
    await user.type(screen.getByLabelText('Legal name (Vietnamese)'), 'Công ty TNHH Acme');
    await user.type(screen.getByLabelText('Legal entity tax code'), '0101234567');
    await next();
    await user.click(await screen.findByRole('combobox', { name: 'Plan' }));
    await user.click(await screen.findByTitle('STANDARD v1'));
    await user.click(screen.getByLabelText('Payroll'));
    await next();
    await user.type(await screen.findByLabelText('Owner full name'), 'Nguyễn Văn A');
    await user.type(screen.getByLabelText('Owner e-mail'), 'owner@acme.vn');
    await next();
  }

  it('walks the wizard, provisions and shows every step done', async () => {
    let body: Record<string, unknown> | undefined;
    let key: string | null = null;
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      http.get(`${API}/platform/commercial/plans`, () =>
        HttpResponse.json([{ id: PLAN, planCode: 'STANDARD', version: 1, validFrom: '2026-01-01' }]),
      ),
      http.post(`${API}/platform/tenants`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        key = request.headers.get('Idempotency-Key');
        return HttpResponse.json(run(), { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/tenants/new');
    await fillWizard(user);
    expect(screen.getByText('STANDARD v1')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Provision' }));
    expect(await screen.findByText(/Tenant provisioned in 70 s/)).toBeInTheDocument();
    expect(screen.getByText('Owner account')).toBeInTheDocument();
    expect(key).toBeTruthy();
    expect(body).toMatchObject({
      slug: 'acme',
      name: 'Acme Việt Nam',
      trial: false,
      billingParty: { buyerTaxCode: '0101234567', buyerName: 'Công ty Acme' },
      legalEntity: { code: 'ACME', taxCode: '0101234567' },
      subscription: {
        planVersionId: PLAN,
        billingCycle: 'MONTHLY',
        modules: [{ code: 'core' }, { code: 'pay' }],
      },
      owner: { email: 'owner@acme.vn', fullName: 'Nguyễn Văn A', locale: 'vi-VN' },
    });
  }, 30_000);

  it('shows the failed step and the rollback', async () => {
    const failed = run({
      status: 'ROLLED_BACK',
      error: 'Keycloak unreachable',
      steps: [
        { step: 'TENANT', status: 'DONE', finishedAt: '2026-12-01T02:00:01Z' },
        {
          step: 'IDENTITY',
          status: 'FAILED',
          finishedAt: '2026-12-01T02:00:02Z',
          error: 'Keycloak unreachable',
        },
      ],
    });
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN, R.PLATFORM_OPS])),
      http.get(`${API}/platform/tenants/provisioning-runs/${RUN}`, () => HttpResponse.json(failed)),
    );
    await changeLanguage('en');
    renderConsole(`/platform/tenants/runs/${RUN}`);
    expect(await screen.findByText(/Provisioning failed and was rolled back/)).toBeInTheDocument();
    expect(screen.getAllByText('Keycloak unreachable').length).toBeGreaterThan(0);
  });

  it('is closed to an operator without COMMERCIAL_ADMIN', async () => {
    server.use(sessionHandler(operator([R.PLATFORM_OPS])));
    await changeLanguage('en');
    renderConsole('/platform/tenants/new');
    expect(await screen.findByText('Not allowed')).toBeInTheDocument();
  });
});

describe('TenantDetailPage', () => {
  it('changes the state with a reason and shows the history', async () => {
    let body: unknown;
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      ...tenantHandlers(),
      http.post(`${API}/platform/tenants/${T1}/state`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(view({ state: 'SUSPENDED', suspensionMode: 'READ_ONLY' }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole(`/platform/tenants/${T1}`);
    expect(await screen.findByText('provisioned')).toBeInTheDocument();
    await user.click(screen.getByRole('combobox', { name: 'New state' }));
    await user.click(await screen.findByTitle('Suspended – read-only'));
    await user.click(screen.getByRole('button', { name: 'Change state' }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    expect(await within(modal).findByText('Please enter a reason')).toBeInTheDocument();
    await user.type(within(modal).getByLabelText('Reason'), 'Unpaid invoice 11/2026');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(body).toEqual({ target: 'SUSPENDED_READ_ONLY', reason: 'Unpaid invoice 11/2026' }),
    );
    expect(await screen.findAllByText('Suspended – read-only')).not.toHaveLength(0);
  });

  it('shows a refused transition', async () => {
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      ...tenantHandlers(),
      http.post(`${API}/platform/tenants/${T1}/state`, () =>
        problem(422, 'invalid-transition', 'ACTIVE -> TERMINATED'),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole(`/platform/tenants/${T1}`);
    await user.click(await screen.findByRole('combobox', { name: 'New state' }));
    await user.click(await screen.findByTitle('Terminating (retention)'));
    await user.click(screen.getByRole('button', { name: 'Change state' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Reason'), 'Contract ended');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    expect(
      await within(modal).findByText('This transition is not valid from the current state.'),
    ).toBeInTheDocument();
  });

  it('gives platform ops the ops tab but no state change and no commercial tabs', async () => {
    server.use(sessionHandler(operator([R.PLATFORM_OPS])), ...tenantHandlers());
    await changeLanguage('en');
    renderConsole(`/platform/tenants/${T1}`);
    expect(await screen.findByText('provisioned')).toBeInTheDocument();
    expect(screen.queryByText('Change the state')).not.toBeInTheDocument();
    expect(screen.queryByRole('tab', { name: 'Billing parties' })).not.toBeInTheDocument();
    expect(screen.queryByRole('tab', { name: 'Subscriptions & entitlements' })).not.toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Ring, toggles & quotas' })).toBeInTheDocument();
  });

  it("lets platform ops delete a terminated dedicated tenant's realm with a reason", async () => {
    const realm = 'yhrm-t-acme';
    let purged = false;
    let body: unknown;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(
        `${API}/platform/tenants/${T1}`,
        () =>
          HttpResponse.json(
            view({
              state: 'TERMINATED',
              tier: 'DEDICATED',
              identityRealm: realm,
              identityPurgedAt: purged ? '2026-12-09T03:00:00Z' : null,
            }),
          ),
        ...tenantHandlers(),
      ),
      http.post(`${API}/platform/tenants/${T1}/purge/identity`, async ({ request }) => {
        body = await request.json();
        purged = true;
        return HttpResponse.json({
          tenantId: T1,
          realm,
          status: 'DELETED',
          purgedAt: '2026-12-09T03:00:00Z',
        });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole(`/platform/tenants/${T1}`);
    expect(await screen.findByText(realm)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Delete identity realm' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Reason'), 'OPS-77 purge');
    await user.click(within(modal).getByRole('button', { name: 'Delete identity realm' }));
    await waitFor(() => expect(body).toEqual({ reason: 'OPS-77 purge' }));
    expect(await screen.findByText(/yhrm-t-acme \(deleted /)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Delete identity realm' })).not.toBeInTheDocument();
  });

  it("lets platform ops delete a terminated shared tenant's Organization and accounts", async () => {
    let purged = false;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/tenants/${T1}`, () =>
        HttpResponse.json(
          view({
            state: 'TERMINATED',
            tier: 'SHARED',
            identityPurgedAt: purged ? '2026-12-09T03:00:00Z' : null,
          }),
        ),
      ),
      ...tenantHandlers(),
      http.post(`${API}/platform/tenants/${T1}/purge/identity`, () => {
        purged = true;
        return HttpResponse.json({
          tenantId: T1,
          tier: 'SHARED',
          organizationId: 'org-1',
          usersDeleted: 12,
          usersKept: 1,
          status: 'DELETED',
          purgedAt: '2026-12-09T03:00:00Z',
        });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole(`/platform/tenants/${T1}`);
    await user.click(await screen.findByRole('button', { name: 'Delete Organization and accounts' }));
    const modal = await screen.findByRole('dialog');
    expect(
      within(modal).getByText('Delete the Organization and accounts of Acme Việt Nam'),
    ).toBeInTheDocument();
    await user.type(within(modal).getByLabelText('Reason'), 'OPS-78 purge');
    await user.click(within(modal).getByRole('button', { name: 'Delete Organization and accounts' }));
    expect(
      await screen.findByText(
        'Organization deleted: 12 accounts deleted, 1 kept because they belong to another tenant',
      ),
    ).toBeInTheDocument();
    expect(await screen.findByText(/Shared realm \(Organization deleted /)).toBeInTheDocument();
  });

  it('offers no realm deletion before the tenant is terminated', async () => {
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/tenants/${T1}`, () =>
        HttpResponse.json(view({ state: 'TERMINATING', tier: 'DEDICATED', identityRealm: 'yhrm-t-acme' })),
      ),
      ...tenantHandlers(),
    );
    await changeLanguage('en');
    renderConsole(`/platform/tenants/${T1}`);
    expect(await screen.findByText('yhrm-t-acme')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Delete identity realm' })).not.toBeInTheDocument();
  });
});

describe('BillingPartiesTab', () => {
  const party: BillingParty = {
    id: 'bp1',
    buyerTaxCode: '0101234567',
    buyerName: 'Công ty Acme',
    buyerAddress: 'Hà Nội',
    einvoiceEmail: 'invoice@acme.vn',
    active: true,
    version: 3,
    legalEntityIds: ['018f0000-0000-7000-8000-0000000001d1'],
  };

  it('lists parties and updates one with its version', async () => {
    let url = '';
    let body: Record<string, unknown> | undefined;
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      ...tenantHandlers(),
      http.get(`${API}/platform/tenants/${T1}/billing-parties`, () => HttpResponse.json([party])),
      http.put(`${API}/platform/tenants/${T1}/billing-parties/bp1`, async ({ request }) => {
        url = request.url;
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json([{ ...party, buyerName: 'Công ty Acme mới', version: 4 }]);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole(`/platform/tenants/${T1}?tab=billing`);
    expect(await screen.findByText('Công ty Acme')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Edit' }));
    const name = await screen.findByLabelText('Buyer name');
    await user.clear(name);
    await user.type(name, 'Công ty Acme mới');
    await user.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(url).toContain('version=3'));
    expect(body).toMatchObject({
      buyerName: 'Công ty Acme mới',
      legalEntityIds: party.legalEntityIds,
      active: true,
    });
    expect(await screen.findByText('Công ty Acme mới')).toBeInTheDocument();
  });
});

describe('CommercialTab', () => {
  it('shows subscriptions, modules and entitlements and ends a module on its last day', async () => {
    let body: unknown;
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      ...tenantHandlers(),
      http.get(`${API}/platform/commercial/tenants/${T1}`, () => HttpResponse.json(commercialView())),
      http.post(`${API}/platform/commercial/tenants/${T1}/modules/m2/end`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(commercialView());
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole(`/platform/tenants/${T1}?tab=commercial`);
    expect(await screen.findByText('STANDARD v1')).toBeInTheDocument();
    expect(screen.getByText('baseline.people.master')).toBeInTheDocument();
    // core and BASELINE rows cannot be ended: one End button per endable row
    const ends = screen.getAllByRole('button', { name: 'End' });
    expect(ends).toHaveLength(2);
    await user.click(ends[0]!);
    const modal = await screen.findByRole('dialog');
    expect(within(modal).getByText(/The module's data stays/)).toBeInTheDocument();
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ lastDay: expect.stringMatching(/^\d{4}-\d{2}-\d{2}$/) }));
  });

  it('adds a module and shows a dependency refusal', async () => {
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      ...tenantHandlers(),
      http.get(`${API}/platform/commercial/tenants/${T1}`, () => HttpResponse.json(commercialView())),
      http.post(`${API}/platform/commercial/tenants/${T1}/modules`, () =>
        problem(422, 'module-dependency', 'att needs hr'),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole(`/platform/tenants/${T1}?tab=commercial`);
    await user.click(await screen.findByRole('button', { name: /Add a module/ }));
    const code = await screen.findByLabelText('Module');
    await user.type(code, 'att');
    await user.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText(/Module dependency matrix violated/)).toBeInTheDocument();
  });
});

describe('UsageTab', () => {
  const report: UsageReport = {
    tenantId: T1,
    usageMonth: '2026-11-01',
    monthEnd: '2026-11-30',
    planCode: 'STANDARD',
    planVersion: 1,
    committedSeats: 100,
    modules: [{ module: 'pay', billablePersons: '153', legalEntities: 2, billedQuantity: '153' }],
    rows: [],
  };

  it('shows the month-end report and builds the CSV', async () => {
    let month = '';
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      ...tenantHandlers(),
      http.get(`${API}/platform/commercial/tenants/${T1}/usage`, ({ request }) => {
        month = new URL(request.url).searchParams.get('month') ?? '';
        return HttpResponse.json(report);
      }),
    );
    await changeLanguage('en');
    renderConsole(`/platform/tenants/${T1}?tab=usage`);
    expect(await screen.findByText('30/11/2026')).toBeInTheDocument();
    expect(month).toMatch(/^\d{4}-\d{2}$/);
    expect(screen.getByRole('button', { name: /Export CSV/ })).toBeEnabled();
    expect(usageCsv(report, ['m', 'mod', 'le', 'b', 'c', 'q'])).toContain('2026-11,pay,2,153,100,153');
  });
});

describe('ActivationsTab', () => {
  const pending: Activation = {
    tenantId: T1,
    id: 'a1',
    email: 'owner@acme.vn',
    status: 'PENDING',
    sentAt: '2026-12-01T02:00:00Z',
    expiresAt: '2026-12-04T02:00:00Z',
  };

  it('resends the owner activation link', async () => {
    let resent = false;
    server.use(
      sessionHandler(operator([R.COMMERCIAL_ADMIN])),
      ...tenantHandlers(),
      http.get(`${API}/platform/tenants/${T1}/owner-activations`, () => HttpResponse.json([pending])),
      http.post(`${API}/platform/tenants/${T1}/owner-activations`, () => {
        resent = true;
        return HttpResponse.json([
          { ...pending, status: 'SUPERSEDED' },
          { ...pending, id: 'a2' },
        ]);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole(`/platform/tenants/${T1}?tab=activations`);
    expect(await screen.findByText('owner@acme.vn')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Resend the activation link/ }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(resent).toBe(true));
    expect(await screen.findByText('Superseded')).toBeInTheDocument();
  });

  it('hides the resend from platform ops', async () => {
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      ...tenantHandlers(),
      http.get(`${API}/platform/tenants/${T1}/owner-activations`, () => HttpResponse.json([pending])),
    );
    await changeLanguage('en');
    renderConsole(`/platform/tenants/${T1}?tab=activations`);
    expect(await screen.findByText('owner@acme.vn')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Resend the activation link/ })).not.toBeInTheDocument();
  });
});

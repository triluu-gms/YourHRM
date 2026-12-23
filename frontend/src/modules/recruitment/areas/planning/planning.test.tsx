import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meFixture } from '@/test/fixtures';
import type { Me } from '@/shared/auth';
import { changeLanguage } from '@/shared/i18n';
import { RecruitmentPermissions as P } from '../../permissions';
import type { AgeingReport, Opening, Requisition, StaffingPlan } from './api';
import { PlansPage } from './PlansPage';
import { PlanDetailPage } from './PlanDetailPage';
import { RequisitionDetailPage } from './RequisitionDetailPage';
import { OpeningDetailPage } from './OpeningDetailPage';
import { PlanningReportsPage } from './PlanningReportsPage';
import { planningMenu } from './menu';
import viPlanning from './i18n/vi.json';

const LE = '018f0000-0000-7000-8000-0000000000b1';
const UNIT = '018f0000-0000-7000-8000-0000000000b2';
const PLAN = '018f0000-0000-7000-8000-0000000000b3';
const REQ = '018f0000-0000-7000-8000-0000000000b4';
const OPEN = '018f0000-0000-7000-8000-0000000000b5';
const POST = '018f0000-0000-7000-8000-0000000000b6';

/** The admin fixture plus the given recruitment permissions (the shared fixture has none). */
function meWithRec(...codes: string[]): Me {
  return {
    ...meFixture,
    permissions: [
      ...meFixture.permissions,
      ...codes.map((code) => ({ code, scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }] })),
    ],
  };
}

const ALL = Object.values(P);

const plan: StaffingPlan = {
  id: PLAN,
  legalEntityId: LE,
  planCode: 'FY2027',
  name: 'Kế hoạch 2027',
  periodStart: '2027-01-01',
  periodEnd: '2027-12-31',
  planVersion: 1,
  currencyCode: 'VND',
  status: 'DRAFT',
  costVisible: false,
  totalPlannedHc: 3,
  totalPlannedFte: 3,
  totalCostPeriod: null,
  version: 1,
  lines: [
    {
      id: 'l1',
      orgUnitId: UNIT,
      proposedPositionRef: 'Kỹ sư Java',
      plannedHc: 3,
      plannedFte: 3,
      plannedHires: 1,
      plannedExits: 0,
      budgetCostMonth: null,
      remapStatus: 'ORG_UNIT_MOVED',
      version: 1,
    },
  ],
};

const requisition: Requisition = {
  id: REQ,
  code: 'REQ-2026-0001',
  legalEntityId: LE,
  orgUnitId: UNIT,
  orgUnitName: 'Phòng Kinh doanh',
  classification: 'OVER_PLAN',
  vacancies: 2,
  filledCount: 0,
  reservedCount: 0,
  openVacancies: 2,
  reason: 'NEW',
  employmentType: 'FULL_TIME',
  compensationVisible: false,
  currencyCode: 'VND',
  outOfBand: false,
  hiringTeam: [],
  status: 'APPROVED',
  createdAt: '2026-12-01T00:00:00Z',
  version: 2,
};

const opening: Opening = {
  id: OPEN,
  requisitionId: REQ,
  requisitionCode: 'REQ-2026-0001',
  requisitionStatus: 'APPROVED',
  legalEntityId: LE,
  orgUnitId: UNIT,
  code: 'JOB-2026-0001',
  titleVi: 'Nhân viên kinh doanh',
  requirements: 'Ưu tiên nam',
  vacancies: 2,
  salaryDisplay: 'NEGOTIABLE',
  visibility: 'PUBLIC',
  status: 'OPEN',
  version: 1,
  contentWarnings: [{ field: 'requirements', keyword: 'ưu tiên nam', excerpt: 'ưu tiên nam' }],
  postings: [{ id: POST, openingId: OPEN, channel: 'TOPCV', status: 'DRAFT', currencyCode: 'VND', attempts: 0, updatedAt: '2026-12-21T00:00:00Z' }],
};

const lookups = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { legalNameVi: 'Công ty A', shortName: 'Cty A' } }])),
  http.get(`${API}/core/org-units`, () => HttpResponse.json([{ id: UNIT, code: 'SALES', nameVi: 'Phòng Kinh doanh', legalEntityId: LE }])),
];

describe('planning menu', () => {
  it('lives in the recruitment workspace with one entry per page', () => {
    expect(planningMenu[0]?.workspace).toBe('recruitment');
    expect(planningMenu[0]?.children?.map((c) => c.path)).toEqual([
      '/recruitment/staffing-plans',
      '/recruitment/requisitions',
      '/recruitment/openings',
      '/recruitment/planning-reports',
    ]);
  });
});

describe('PlansPage', () => {
  it('lists plans and creates one', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithRec(...ALL))),
      http.get(`${API}/recruitment/staffing-plans`, () => HttpResponse.json([plan])),
      http.post(`${API}/recruitment/staffing-plans`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...plan, id: 'new' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PlansPage />);
    expect(await screen.findByText('FY2027')).toBeInTheDocument();
    expect(screen.getByText('Draft')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /New staffing plan/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Plan code'), 'FY2028');
    await user.type(within(drawer).getByLabelText('Name'), 'KH 2028');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    // legal entity and period are required: nothing is sent yet
    expect(body).toBeUndefined();
  });

  it('hides the create action without the update permission', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithRec(P.PLAN_VIEW))),
      http.get(`${API}/recruitment/staffing-plans`, () => HttpResponse.json([plan])),
    );
    await changeLanguage('en');
    renderPage(<PlansPage />);
    expect(await screen.findByText('FY2027')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New staffing plan/ })).not.toBeInTheDocument();
  });
});

describe('PlanDetailPage', () => {
  it('shows lines without cost, the remap flag and submits', async () => {
    let submitted = false;
    let remapped = false;
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithRec(...ALL))),
      http.get(`${API}/recruitment/staffing-plans/${PLAN}`, () => HttpResponse.json(plan)),
      http.post(`${API}/recruitment/staffing-plans/${PLAN}/lines/l1/confirm-remap`, () => {
        remapped = true;
        return HttpResponse.json(plan.lines[0]);
      }),
      http.post(`${API}/recruitment/staffing-plans/${PLAN}/submit`, () => {
        submitted = true;
        return HttpResponse.json({ ...plan, status: 'PENDING_APPROVAL' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PlanDetailPage planId={PLAN} />);
    expect(await screen.findByText('Kỹ sư Java')).toBeInTheDocument();
    expect(screen.getByText('No permission to see cost')).toBeInTheDocument();
    expect(screen.queryByText('Cost / month')).not.toBeInTheDocument();
    expect(screen.getByText('Needs remapping')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Keep as is' }));
    await waitFor(() => expect(remapped).toBe(true));

    await user.click(screen.getByRole('button', { name: 'Submit for approval' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(submitted).toBe(true));
  });

  it('shows how many lines the pre-fill created and updated (D-rec-r2-int-02)', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithRec(...ALL))),
      http.get(`${API}/recruitment/staffing-plans/${PLAN}`, () => HttpResponse.json(plan)),
      http.post(`${API}/recruitment/staffing-plans/${PLAN}/prefill`, () =>
        HttpResponse.json({ actualsAvailable: true, linesCreated: 4, linesUpdated: 7 }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PlanDetailPage planId={PLAN} />);
    await user.click(await screen.findByRole('button', { name: 'Pre-fill actuals from People' }));
    expect(await screen.findByText('4 lines created, 7 updated')).toBeInTheDocument();

    await changeLanguage('vi');
    await user.click(await screen.findByRole('button', { name: viPlanning.plan.prefill }));
    expect(await screen.findByText('Đã tạo 4 dòng, cập nhật 7 dòng')).toBeInTheDocument();
  });

  it('warns while the employer on-cost rate is 0 (D-rec-dev1-04)', async () => {
    const warned: StaffingPlan = {
      ...plan,
      lines: plan.lines.map((l) => ({ ...l, onCostRate: 0, remapStatus: 'OK' })),
      warnings: [{ code: 'on-cost-rate-zero', message: 'x', settingZero: true, lineIds: ['l1'] }],
    };
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithRec(...ALL))),
      http.get(`${API}/recruitment/staffing-plans/${PLAN}`, () => HttpResponse.json(warned)),
    );
    await changeLanguage('vi');
    renderPage(<PlanDetailPage planId={PLAN} />);
    const alert = await screen.findByRole('alert');
    expect(within(alert).getByText('Chưa cấu hình chi phí NSDLĐ')).toBeInTheDocument();
    expect(within(alert).getByText(/rec\.plan_on_cost_rate/)).toBeInTheDocument();
    expect(within(alert).getByText(/1 dòng kế hoạch/)).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Tỷ lệ chi phí NSDLĐ' })).toBeInTheDocument();
  });

  it('shows no on-cost warning once the rate is configured', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithRec(...ALL))),
      http.get(`${API}/recruitment/staffing-plans/${PLAN}`, () =>
        HttpResponse.json({ ...plan, lines: plan.lines.map((l) => ({ ...l, onCostRate: 0.215, remapStatus: 'OK' })), warnings: [] }),
      ),
    );
    await changeLanguage('en');
    renderPage(<PlanDetailPage planId={PLAN} />);
    expect(await screen.findByText(/^21[.,]5%$/)).toBeInTheDocument();
    expect(screen.queryByText('Employer on-cost not configured')).not.toBeInTheDocument();
  });
});

describe('RequisitionDetailPage', () => {
  it('shows the classification and puts an approved requisition on hold', async () => {
    let held = false;
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithRec(...ALL))),
      http.get(`${API}/recruitment/requisitions/${REQ}`, () => HttpResponse.json(requisition)),
      http.get(`${API}/recruitment/requisitions/${REQ}/plan-check`, () =>
        HttpResponse.json({ classification: 'OVER_PLAN', plannedHc: 2, actualHc: 2, available: 0 }),
      ),
      http.get(`${API}/recruitment/openings`, () => HttpResponse.json([opening])),
      http.post(`${API}/recruitment/requisitions/${REQ}/hold`, () => {
        held = true;
        return HttpResponse.json({ ...requisition, status: 'ON_HOLD' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RequisitionDetailPage requisitionId={REQ} />);
    expect((await screen.findAllByText('Over plan')).length).toBeGreaterThan(0);
    expect(await screen.findByText('JOB-2026-0001')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /New job opening/ })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Put on hold' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(held).toBe(true));
  });

  it('shows the hiring team and picks team roles from the fixed catalogue (D-rec-int-07)', async () => {
    const HM = '018f0000-0000-7000-8000-0000000000c1';
    const OLD = '018f0000-0000-7000-8000-0000000000c2';
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithRec(...ALL))),
      http.get(`${API}/recruitment/requisitions/${REQ}`, () =>
        HttpResponse.json({
          ...requisition,
          status: 'APPROVED',
          hiringTeam: [
            { userAccountId: HM, role: 'HIRING_MANAGER' },
            { userAccountId: OLD, role: 'Trưởng phòng' },
          ],
        }),
      ),
      http.get(`${API}/recruitment/requisitions/${REQ}/plan-check`, () => HttpResponse.json({ classification: 'OVER_PLAN' })),
      http.get(`${API}/recruitment/openings`, () => HttpResponse.json([])),
      http.post(`${API}/recruitment/openings`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...opening, id: 'new' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RequisitionDetailPage requisitionId={REQ} />);
    expect(await screen.findByText(/Hiring manager · 018f0000/)).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /New job opening/ }));
    const drawer = await screen.findByRole('dialog');
    // only the catalogue member carries over; the legacy free-text role is dropped for a re-pick
    expect(within(drawer).getAllByRole('combobox', { name: 'Role' })).toHaveLength(1);
    await user.click(within(drawer).getByRole('button', { name: 'Add member' }));
    const users = within(drawer).getAllByLabelText('User account id');
    await user.type(users[1] as HTMLElement, OLD);
    await user.click(within(drawer).getAllByRole('combobox', { name: 'Role' })[1] as HTMLElement);
    for (const label of ['Hiring manager', 'Interviewer', 'Coordinator']) {
      expect(document.querySelector(`.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${label}"]`)).not.toBeNull();
    }
    const option = await waitFor(() => {
      const el = document.querySelector('.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="Coordinator"]');
      expect(el).not.toBeNull();
      return el as HTMLElement;
    });
    await user.click(option);
    await user.type(within(drawer).getByLabelText('Title (VI)'), 'Kế toán');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toBeDefined());
    expect(body?.hiringTeam).toEqual([
      { userAccountId: HM, role: 'HIRING_MANAGER' },
      { userAccountId: OLD, role: 'COORDINATOR' },
    ]);
  });
});

describe('OpeningDetailPage', () => {
  it('warns about discriminatory terms and publishes after the acknowledgement', async () => {
    const bodies: Record<string, unknown>[] = [];
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithRec(...ALL))),
      http.get(`${API}/recruitment/openings/${OPEN}`, () => HttpResponse.json(opening)),
      http.post(`${API}/recruitment/postings/${POST}/publish`, async ({ request }) => {
        const b = (await request.json()) as Record<string, unknown>;
        bodies.push(b);
        if (!b.acknowledgeWarnings) return problem(422, 'discriminatory-content');
        return HttpResponse.json({ ...opening.postings[0], status: 'PUBLISHED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<OpeningDetailPage openingId={OPEN} />);
    expect(await screen.findByText('Possibly discriminatory content')).toBeInTheDocument();
    expect(screen.getByText('TopCV')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Publish' }));
    await user.click(await screen.findByRole('button', { name: 'Reviewed, publish anyway' }));
    await waitFor(() => expect(bodies).toHaveLength(2));
    expect(bodies[1]).toMatchObject({ acknowledgeWarnings: true });
  });
  it('shows how many board applications were received and added (D-rec-r2-int-02)', async () => {
    const published: Opening = { ...opening, postings: opening.postings.map((x) => ({ ...x, status: 'PUBLISHED' })) };
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithRec(...ALL))),
      http.get(`${API}/recruitment/openings/${OPEN}`, () => HttpResponse.json(published)),
      http.post(`${API}/recruitment/postings/${POST}/import-applications`, () =>
        HttpResponse.json({ received: 5, imported: 3, duplicates: 2 }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<OpeningDetailPage openingId={OPEN} />);
    await user.click(await screen.findByRole('button', { name: 'Import applications' }));
    expect(await screen.findByText('5 received, 3 added')).toBeInTheDocument();
  });
});

describe('recruitment i18n', () => {
  it('uses ICU single braces for frontend interpolation, never {{…}} (D-rec-r2-int-02)', () => {
    const files = import.meta.glob<Record<string, unknown>>('../*/i18n/*.json', { eager: true, import: 'default' });
    const doubled: string[] = [];
    const walk = (file: string, path: string, v: unknown) => {
      if (typeof v === 'string' && v.includes('{{')) doubled.push(`${file}:${path}`);
      else if (v && typeof v === 'object') Object.entries(v).forEach(([k, c]) => walk(file, path ? `${path}.${k}` : k, c));
    };
    Object.entries(files).forEach(([file, json]) => walk(file, '', json));
    expect(Object.keys(files).length).toBeGreaterThan(4);
    expect(doubled).toEqual([]);
  });
});

describe('PlanningReportsPage', () => {
  it('shows the requisition ageing report', async () => {
    const report: AgeingReport = {
      rows: [
        {
          id: REQ,
          code: 'REQ-2026-0001',
          orgUnitId: UNIT,
          orgUnitName: 'Phòng Kinh doanh',
          classification: 'WITHIN_PLAN',
          status: 'APPROVED',
          vacancies: 2,
          openVacancies: 2,
          createdAt: '2026-10-01T00:00:00Z',
          daysOpen: 82,
          approvalCycleDays: 3.5,
          ageingBucket: '61-90',
        },
      ],
      byStatus: { APPROVED: 1 },
      byAgeing: { '0-30': 0, '31-60': 0, '61-90': 1, '90+': 0 },
      averageApprovalCycleDays: 3.5,
      openVacancies: 2,
    };
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithRec(...ALL))),
      http.get(`${API}/recruitment/reports/requisition-ageing`, () => HttpResponse.json(report)),
    );
    await changeLanguage('en');
    renderPage(<PlanningReportsPage />);
    expect(await screen.findByText('REQ-2026-0001')).toBeInTheDocument();
    expect(screen.getByText('82')).toBeInTheDocument();
    expect(screen.getByText('Within plan')).toBeInTheDocument();
  });
});

import { describe, expect, it } from 'vitest';
import dayjs from 'dayjs';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { meFixture } from '@/test/fixtures';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { Impact, MappingCandidates, OrgChart, ReorgPackage } from './api';
import { ReorgPackageDetailPage } from './ReorgPackageDetailPage';
import { ReorgPackagesPage } from './ReorgPackagesPage';
import { OrgChartPage } from './OrgChartPage';

const LE = '018f0000-0000-7000-8000-000000000e01';
const PKG = '018f0000-0000-7000-8000-000000000e02';
const UNIT_A = '018f0000-0000-7000-8000-000000000e03';
const UNIT_B = '018f0000-0000-7000-8000-000000000e04';
const ROOT = '018f0000-0000-7000-8000-000000000e05';
const POS = '018f0000-0000-7000-8000-000000000e06';
const EMP = '018f0000-0000-7000-8000-000000000e07';

const meWithReorg = (...codes: string[]) => ({
  ...meFixture,
  permissions: [
    ...meFixture.permissions,
    ...codes.map((code) => ({
      code,
      scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }],
    })),
  ],
});
const ALL = ['core.reorg.view', 'core.reorg.manage', 'core.reorg.backdate', 'core.org_chart.view', 'core.position.view'];

const unit = (id: string, code: string, parentId: string | null, depth: number) => ({
  id,
  code,
  versionId: id.replace('e0', 'f0'),
  validFrom: '2026-01-01',
  nameVi: `Đơn vị ${code}`,
  typeId: '018f0000-0000-7000-8000-000000000e99',
  parentId,
  legalEntityId: LE,
  sortOrder: 1,
  status: 'ACTIVE',
  depth,
  version: 0,
});

const draft = (effectiveDate: string): ReorgPackage => ({
  id: PKG,
  code: 'RO-2027-01',
  name: 'Sáp nhập phòng A vào B',
  effectiveDate,
  legalEntityId: LE,
  legalEntityCode: 'HQ',
  retro: false,
  status: 'DRAFT',
  version: 4,
  changes: [
    {
      id: '018f0000-0000-7000-8000-000000000e10',
      seqNo: 1,
      changeType: 'MERGE',
      orgUnitId: UNIT_A,
      orgUnitCode: 'A',
      orgUnitName: 'Đơn vị A',
      targetOrgUnitId: UNIT_B,
      targetCode: 'B',
      targetName: 'Đơn vị B',
      attributes: {},
      status: 'PENDING',
    },
  ],
  mappings: [],
});

const candidates: MappingCandidates[] = [
  {
    orgUnitId: UNIT_A,
    orgUnitCode: 'A',
    orgUnitName: 'Đơn vị A',
    changeType: 'MERGE',
    allowedTargets: [UNIT_B],
    proposedTarget: UNIT_B,
    positions: [{ positionId: POS, code: 'PA', title: 'Trưởng nhóm', holderCount: 1, mappedTo: null, closesIfUnmapped: true }],
    employees: [{ employmentId: EMP, assignmentKey: null, employeeNo: 'E1', displayName: 'Nguyễn Văn A', positionId: POS }],
  },
];

const handlers = (pkg: ReorgPackage) => [
  http.get(`${API}/core/me`, () => HttpResponse.json(meWithReorg(...ALL))),
  http.get(`${API}/core/reorg-packages/${PKG}`, () => HttpResponse.json(pkg)),
  http.get(`${API}/core/reorg-packages/${PKG}/mapping-candidates`, () => HttpResponse.json(candidates)),
  http.get(`${API}/core/org-units`, () =>
    HttpResponse.json([unit(ROOT, 'ROOT', null, 0), unit(UNIT_A, 'A', ROOT, 1), unit(UNIT_B, 'B', ROOT, 1)]),
  ),
  http.get(`${API}/core/positions`, () => HttpResponse.json([])),
  http.get(`${API}/core/org-unit-types`, () => HttpResponse.json([])),
];

describe('ReorgPackagesPage', () => {
  it('lists packages with status and the retro flag', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithReorg(...ALL))),
      http.get(`${API}/core/reorg-packages`, () =>
        HttpResponse.json([{ ...draft('2026-12-01'), retro: true, status: 'PENDING_APPROVAL' }]),
      ),
    );
    await changeLanguage('en');
    renderPage(<ReorgPackagesPage />, { path: '/core/reorg-packages' });
    const row = (await screen.findByText('RO-2027-01')).closest('tr')!;
    expect(within(row).getByText('Pending approval')).toBeInTheDocument();
    expect(within(row).getByText('Retroactive')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /New package/ })).toBeInTheDocument();
  }, 20_000);
});

describe('ReorgPackageDetailPage', () => {
  it('saves the mapping of a closing unit and shows the impact analysis', async () => {
    let saved: { mappings: Array<Record<string, unknown>> } | undefined;
    const impact: Impact = {
      packageId: PKG,
      effectiveDate: '2027-01-01',
      retro: false,
      affectedUnits: 2,
      affectedPositions: 1,
      affectedEmployees: 1,
      openRequisitions: 0,
      openWorkflowInstances: 3,
      scopedRoleAssignments: 0,
      units: [],
      issues: [{ code: 'position-will-close', severity: 'WARNING', message: 'Empty position PX closes' }],
      valid: true,
    };
    server.use(
      ...handlers(draft('2027-01-01')),
      http.put(`${API}/core/reorg-packages/${PKG}/mappings`, async ({ request }) => {
        saved = (await request.json()) as typeof saved;
        return HttpResponse.json(draft('2027-01-01'));
      }),
      http.post(`${API}/core/reorg-packages/${PKG}/impact`, () => HttpResponse.json(impact)),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ReorgPackageDetailPage packageId={PKG} />, { path: `/core/reorg-packages/${PKG}` });

    expect(await screen.findByText('RO-2027-01 – Sáp nhập phòng A vào B')).toBeInTheDocument();
    expect(await screen.findByText('Nguyễn Văn A')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Save mapping' }));
    await waitFor(() => expect(saved).toBeDefined());
    // the proposed target (merge target) is used for both the position and the employee
    expect(saved!.mappings).toEqual([
      { mappingType: 'POSITION', positionId: POS, fromOrgUnitId: UNIT_A, toOrgUnitId: UNIT_B },
      expect.objectContaining({ mappingType: 'EMPLOYEE', employmentId: EMP, toOrgUnitId: UNIT_B, employeeNo: 'E1' }),
    ]);

    await user.click(screen.getByRole('button', { name: 'Run analysis' }));
    expect(await screen.findByText('The package is valid and can be submitted')).toBeInTheDocument();
    expect(screen.getByTestId('impact-counts')).toHaveTextContent('Running workflows: 3');
    expect(screen.getByText('Empty position PX closes')).toBeInTheDocument();
  }, 30_000);

  it('asks for a reason before submitting a retroactive package and shows a refusal', async () => {
    let body: Record<string, unknown> | undefined;
    const past = dayjs().subtract(10, 'day').format('YYYY-MM-DD');
    server.use(
      ...handlers(draft(past)),
      http.post(`${API}/core/reorg-packages/${PKG}/submit`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return problem(403, 'reorg-backdate-forbidden', 'no');
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ReorgPackageDetailPage packageId={PKG} />, { path: `/core/reorg-packages/${PKG}` });

    await user.click(await screen.findByRole('button', { name: 'Submit for approval' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('Retroactive package')).toBeInTheDocument();
    await user.type(within(dialog).getByLabelText('Reason for the retroactive date'), 'Quyết định ký trễ');
    await user.click(within(dialog).getByRole('button', { name: /OK/ }));

    expect(await within(dialog).findByText('You may not make retroactive restructuring changes.')).toBeInTheDocument();
    expect(body).toEqual({ retroReason: 'Quyết định ký trễ', version: 4 });
  }, 30_000);

  it('tells a Tenant Owner that the package was self-approved (CORE-P2-01/02)', async () => {
    server.use(
      ...handlers(draft('2027-01-01')),
      http.post(`${API}/core/reorg-packages/${PKG}/submit`, () =>
        HttpResponse.json({ ...draft('2027-01-01'), status: 'SCHEDULED', version: 6 }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ReorgPackageDetailPage packageId={PKG} />, { path: `/core/reorg-packages/${PKG}` });

    await user.click(await screen.findByRole('button', { name: 'Submit for approval' }));
    expect(await screen.findByText(/self-approved by you as the Tenant Owner/)).toBeInTheDocument();
    expect(screen.queryByText('Submitted for approval')).not.toBeInTheDocument();
  }, 30_000);
});

describe('OrgChartPage', () => {
  const chart: OrgChart = {
    asOf: '2026-12-22',
    withPositions: true,
    units: [
      { id: ROOT, code: 'ROOT', name: 'Công ty', parentId: null, depth: 0, positionCount: 0, fteBudget: 0, filledFte: 0, vacantPositions: 0, holderCount: 0, inRecruitment: 0, managerName: 'Trần Thị B' },
      { id: UNIT_A, code: 'A', name: 'Phòng A', parentId: ROOT, depth: 1, positionCount: 1, fteBudget: 2, filledFte: 1, vacantPositions: 1, holderCount: 1, inRecruitment: 1 },
      { id: UNIT_B, code: 'B', name: 'Phòng B', parentId: ROOT, depth: 1, positionCount: 0, fteBudget: 0, filledFte: 0, vacantPositions: 0, holderCount: 0, inRecruitment: 0 },
    ],
    positions: [
      { id: POS, code: 'PA', title: 'Trưởng nhóm', orgUnitId: UNIT_A, status: 'ACTIVE', critical: false, fteBudget: 2, filledFte: 1, vacant: true, inRecruitment: 1, holders: [{ employmentId: EMP, employeeNo: 'E1', displayName: 'Nguyễn Văn A', fte: 1 }] },
    ],
  };

  it('renders the tree with figures, collapses a branch and filters by search', async () => {
    const seen: URLSearchParams[] = [];
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithReorg(...ALL))),
      http.get(`${API}/core/org-units`, () => HttpResponse.json([])),
      http.get(`${API}/core/org-chart`, ({ request }) => {
        seen.push(new URL(request.url).searchParams);
        return HttpResponse.json(chart);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<OrgChartPage />, { path: '/core/org-chart' });

    const a = await screen.findByTestId('unit-A');
    expect(a).toHaveTextContent('1 positions · 1/2 FTE · 1 vacant');
    expect(a).toHaveTextContent('1 in recruitment');
    expect(screen.getByTestId('unit-ROOT')).toHaveTextContent('Manager: Trần Thị B');

    await user.click(screen.getByRole('switch', { name: 'Show positions' }));
    await waitFor(() => expect(seen.at(-1)!.get('positions')).toBe('true'));
    expect(await screen.findByText(/Nguyễn Văn A/)).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'ROOT' }));
    expect(screen.queryByTestId('unit-A')).not.toBeInTheDocument();

    await user.type(screen.getByPlaceholderText('Find a unit or person…'), 'phòng b');
    expect(await screen.findByTestId('unit-B')).toBeInTheDocument();
    expect(screen.queryByTestId('unit-A')).not.toBeInTheDocument();
  }, 30_000);
});

import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { meFixture } from '@/test/fixtures';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { OccupancyReport, Position } from './api';
import { PositionsPage } from './PositionsPage';

const LE = '018f0000-0000-7000-8000-000000000da1';
const UNIT = '018f0000-0000-7000-8000-000000000da2';
const JOB = '018f0000-0000-7000-8000-000000000da3';
const POS = '018f0000-0000-7000-8000-000000000da4';

/** The shared fixture predates the Dev1 permissions: add them (all tenant-wide) or a subset. */
const meWithPositions = (...codes: string[]) => ({
  ...meFixture,
  permissions: [
    ...meFixture.permissions,
    ...codes.map((code) => ({
      code,
      scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }],
    })),
  ],
});

const rep: Position = {
  id: POS,
  code: 'SALES-REP',
  versionId: '018f0000-0000-7000-8000-000000000da5',
  validFrom: '2026-01-01',
  validTo: null,
  title: 'Nhân viên kinh doanh',
  titleOverride: null,
  jobTitleId: JOB,
  jobTitleCode: 'SR',
  jobTitleName: 'Nhân viên kinh doanh',
  orgUnitId: UNIT,
  orgUnitCode: 'SALES',
  orgUnitName: 'Phòng Kinh doanh',
  legalEntityId: LE,
  legalEntityCode: 'HQ',
  fteBudget: 3,
  status: 'ACTIVE',
  critical: false,
  version: 2,
};

const occupancy: OccupancyReport = {
  asOf: '2026-12-22',
  fteBudget: 3,
  filledFte: 2.5,
  vacantFte: 0.5,
  inRecruitment: 1,
  positions: 1,
  vacantPositions: 1,
  rows: [
    {
      positionId: POS,
      code: 'SALES-REP',
      title: 'Nhân viên kinh doanh',
      orgUnitId: UNIT,
      orgUnitName: 'Phòng Kinh doanh',
      status: 'ACTIVE',
      critical: false,
      fteBudget: 3,
      filledFte: 2.5,
      vacantFte: 0.5,
      holderCount: 3,
      inRecruitment: 1,
      overFilled: false,
    },
  ],
};

const handlers = (seen: URLSearchParams[] = []) => [
  http.get(`${API}/core/me`, () =>
    HttpResponse.json(meWithPositions('core.position.view', 'core.position.create', 'core.position.update')),
  ),
  http.get(`${API}/core/positions`, ({ request }) => {
    seen.push(new URL(request.url).searchParams);
    return HttpResponse.json([rep]);
  }),
  http.get(`${API}/core/positions/occupancy`, () => HttpResponse.json(occupancy)),
  http.get(`${API}/core/legal-entities`, () =>
    HttpResponse.json([{ id: LE, code: 'HQ', status: 'ACTIVE', version: 0, current: { legalNameVi: 'Công ty', shortName: 'HQ' } }]),
  ),
  http.get(`${API}/core/org-units`, () =>
    HttpResponse.json([
      {
        id: UNIT,
        code: 'SALES',
        versionId: '018f0000-0000-7000-8000-000000000da6',
        validFrom: '2026-01-01',
        nameVi: 'Phòng Kinh doanh',
        typeId: '018f0000-0000-7000-8000-000000000da7',
        legalEntityId: LE,
        sortOrder: 1,
        status: 'ACTIVE',
        depth: 1,
        version: 0,
      },
    ]),
  ),
  http.get(`${API}/core/job-titles`, () =>
    HttpResponse.json([{ id: JOB, code: 'SR', nameVi: 'Nhân viên kinh doanh', nameEn: 'Sales rep', active: true, version: 0 }]),
  ),
];

describe('PositionsPage', () => {
  it('lists positions with their occupancy and the totals', async () => {
    const seen: URLSearchParams[] = [];
    server.use(...handlers(seen));
    await changeLanguage('en');
    renderPage(<PositionsPage />, { path: '/core/positions' });

    const row = (await screen.findByText('SALES-REP')).closest('tr')!;
    expect(within(row).getByText('SALES – Phòng Kinh doanh')).toBeInTheDocument();
    expect(within(row).getByText('2,5')).toBeInTheDocument();
    expect(within(row).getByText('Active')).toBeInTheDocument();
    expect(await screen.findByTestId('occupancy-totals')).toHaveTextContent(
      'Total: 1 positions · Budget 3 FTE · Filled 2,5 · Vacant 0,5 · In recruitment 1',
    );
    expect(seen[0]!.get('includeSubtree')).toBe('true');
    expect(seen[0]!.get('asOf')).toMatch(/^\d{4}-\d{2}-\d{2}$/);
  }, 30_000);

  it('changes a position from a date with its version and shows the strict-control refusal', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...handlers(),
      http.post(`${API}/core/positions/${POS}/versions`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return problem(409, 'fte-below-filled', 'below');
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PositionsPage />, { path: '/core/positions' });

    await user.click(await screen.findByRole('button', { name: 'Edit SALES-REP' }));
    const drawer = await screen.findByRole('dialog');
    const fte = within(drawer).getByLabelText('FTE budget');
    await user.clear(fte);
    await user.type(fte, '1');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));

    expect(
      await within(drawer).findByText('Strict position control: the FTE budget cannot be below the filled FTE.'),
    ).toBeInTheDocument();
    await waitFor(() => expect(body).toBeDefined());
    expect(body!.version).toBe(2);
    expect((body!.attributes as Record<string, unknown>).fteBudget).toBe(1);
    expect((body!.attributes as Record<string, unknown>).orgUnitId).toBe(UNIT);
  }, 30_000);

  it('hides create and edit without the write permissions', async () => {
    // the first matching handler wins: the reduced identity goes before the defaults
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithPositions('core.position.view'))),
      ...handlers(),
    );
    await changeLanguage('en');
    renderPage(<PositionsPage />, { path: '/core/positions' });

    expect(await screen.findByText('SALES-REP')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New position/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Edit SALES-REP' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'View SALES-REP' })).toBeInTheDocument();
  }, 20_000);
});

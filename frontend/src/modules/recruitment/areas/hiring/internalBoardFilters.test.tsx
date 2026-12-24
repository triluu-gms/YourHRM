import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import './i18n';
import { filterOptions, type InternalJobSummary } from './internalBoardApi';
import { InternalBoardPage } from './InternalBoardPage';

const FIN = '018f0000-0000-7000-8000-00000000a001';
const IT = '018f0000-0000-7000-8000-00000000a002';
const HN = '018f0000-0000-7000-8000-00000000b001';
const HCM = '018f0000-0000-7000-8000-00000000b002';

const job = (n: number, o: Partial<InternalJobSummary>): InternalJobSummary => ({
  id: `018f0000-0000-7000-8000-00000000c00${n}`,
  code: `OP-10${n}`,
  titleVi: `Vị trí ${n}`,
  vacancies: 1,
  ...o,
});

const JOBS: InternalJobSummary[] = [
  job(1, { titleVi: 'Kế toán tổng hợp', titleEn: 'General accountant', orgUnitId: FIN, orgUnitName: 'Phòng Tài chính', locationId: HN, locationName: 'Hà Nội', jobLevelCode: 'L3' }),
  job(2, { titleVi: 'Kế toán thuế', titleEn: 'Tax accountant', orgUnitId: FIN, orgUnitName: 'Phòng Tài chính', locationId: HCM, locationName: 'TP. Hồ Chí Minh', jobLevelCode: 'L2' }),
  job(3, { titleVi: 'Lập trình viên', titleEn: 'Developer', orgUnitId: IT, orgUnitName: 'Phòng CNTT', locationId: HCM, locationName: 'TP. Hồ Chí Minh', jobLevelCode: 'L3' }),
];

/** The board API as the backend filters it (AND of `q`, `orgUnitId`, `locationId`, `jobLevel`); every query is kept. */
function mockBoard() {
  const seen: URLSearchParams[] = [];
  server.use(
    http.get(`${API}/recruitment/internal-board/jobs`, ({ request }) => {
      const p = new URL(request.url).searchParams;
      seen.push(p);
      const q = p.get('q')?.toLowerCase();
      return HttpResponse.json(
        JOBS.filter(
          (j) =>
            (!q || j.titleVi.toLowerCase().includes(q) || !!j.titleEn?.toLowerCase().includes(q)) &&
            (!p.get('orgUnitId') || j.orgUnitId === p.get('orgUnitId')) &&
            (!p.get('locationId') || j.locationId === p.get('locationId')) &&
            (!p.get('jobLevel') || j.jobLevelCode === p.get('jobLevel')),
        ),
      );
    }),
  );
  return seen;
}

/** The query of the board's table (the option source asks for `limit=200` without filters). */
const tableQueries = (seen: URLSearchParams[]) => seen.filter((p) => !p.has('limit'));
const filters = (p: URLSearchParams | undefined) =>
  Object.fromEntries(['q', 'orgUnitId', 'locationId', 'jobLevel'].filter((k) => p?.has(k)).map((k) => [k, p!.get(k)]));

async function choose(user: ReturnType<typeof userEvent.setup>, combobox: string, option: string) {
  await user.click(screen.getByRole('combobox', { name: combobox }));
  await user.click(await screen.findByTitle(option));
}

describe('internal job board filters (D-rec-r4-dev2-01)', () => {
  it('derives the options from the board and combines the org unit filter with the text search', async () => {
    const seen = mockBoard();
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<InternalBoardPage />, { path: '/recruitment/internal-board' });

    expect(await screen.findByText('Developer')).toBeInTheDocument();
    // the option source: the unfiltered board, at the API's maximum page size
    await waitFor(() => expect(seen.some((p) => p.get('limit') === '200' && Object.keys(filters(p)).length === 0)).toBe(true));

    // options are the distinct units of the visible openings, sorted
    await user.click(screen.getByRole('combobox', { name: 'Filter by unit' }));
    expect(await screen.findByTitle('Phòng CNTT')).toBeInTheDocument();
    expect(screen.getAllByTitle('Phòng Tài chính')).toHaveLength(1);
    await user.click(screen.getByTitle('Phòng Tài chính'));

    await waitFor(() => expect(screen.queryByText('Developer')).not.toBeInTheDocument());
    expect(screen.getByText('General accountant')).toBeInTheDocument();
    expect(screen.getByText('Tax accountant')).toBeInTheDocument();
    expect(filters(tableQueries(seen).at(-1))).toEqual({ orgUnitId: FIN });

    // the text search narrows within the unit
    await user.type(screen.getByRole('searchbox', { name: 'Search by code or title' }), 'tax{Enter}');
    await waitFor(() => expect(screen.queryByText('General accountant')).not.toBeInTheDocument());
    expect(screen.getByText('Tax accountant')).toBeInTheDocument();
    expect(filters(tableQueries(seen).at(-1))).toEqual({ q: 'tax', orgUnitId: FIN });
  }, 30_000);

  it('filters by location and job level, shows the no-match text and clears all filters', async () => {
    const seen = mockBoard();
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<InternalBoardPage />, { path: '/recruitment/internal-board' });
    expect(await screen.findByText('General accountant')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Clear filters' })).not.toBeInTheDocument();

    await choose(user, 'Filter by location', 'TP. Hồ Chí Minh');
    await waitFor(() => expect(screen.queryByText('General accountant')).not.toBeInTheDocument());
    await choose(user, 'Filter by job level', 'L3');
    await waitFor(() => expect(screen.queryByText('Tax accountant')).not.toBeInTheDocument());
    expect(screen.getByText('Developer')).toBeInTheDocument();
    expect(filters(tableQueries(seen).at(-1))).toEqual({ locationId: HCM, jobLevel: 'L3' });

    // no opening matches: the empty text says so
    await user.type(screen.getByRole('searchbox', { name: 'Search by code or title' }), 'nurse{Enter}');
    expect(await screen.findByText('No openings match the filters')).toBeInTheDocument();

    // clearing resets the search box and every filter: the whole board is back
    await user.click(screen.getByRole('button', { name: 'Clear filters' }));
    expect(await screen.findByText('General accountant')).toBeInTheDocument();
    expect(screen.getByText('Tax accountant')).toBeInTheDocument();
    expect(screen.getByText('Developer')).toBeInTheDocument();
    expect(screen.getByRole('searchbox', { name: 'Search by code or title' })).toHaveValue('');
    expect(filters(tableQueries(seen).at(-1))).toEqual({});
    expect(screen.queryByRole('button', { name: 'Clear filters' })).not.toBeInTheDocument();
  }, 30_000);

  it('labels the filters in Vietnamese', async () => {
    mockBoard();
    await changeLanguage('vi');
    renderPage(<InternalBoardPage />, { path: '/recruitment/internal-board' });
    expect(await screen.findByText('Kế toán tổng hợp')).toBeInTheDocument();
    expect(screen.getByRole('combobox', { name: 'Lọc theo đơn vị' })).toBeInTheDocument();
    expect(screen.getByRole('combobox', { name: 'Lọc theo địa điểm' })).toBeInTheDocument();
    expect(screen.getByRole('combobox', { name: 'Lọc theo cấp bậc' })).toBeInTheDocument();
    expect(screen.getByText('Tất cả đơn vị')).toBeInTheDocument();
    expect(screen.getByText('Cấp bậc')).toBeInTheDocument();
  }, 30_000);
});

describe('filterOptions', () => {
  it('keeps one option per id or level, sorted, and skips openings without one', () => {
    const o = filterOptions([...JOBS, job(4, { orgUnitId: null, locationId: null, jobLevelCode: null })]);
    expect(o.orgUnits).toEqual([
      { value: IT, label: 'Phòng CNTT' },
      { value: FIN, label: 'Phòng Tài chính' },
    ]);
    expect(o.locations).toEqual([
      { value: HN, label: 'Hà Nội' },
      { value: HCM, label: 'TP. Hồ Chí Minh' },
    ]);
    expect(o.jobLevels).toEqual([
      { value: 'L2', label: 'L2' },
      { value: 'L3', label: 'L3' },
    ]);
  });
});

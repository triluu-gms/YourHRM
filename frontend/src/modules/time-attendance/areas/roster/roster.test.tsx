import { describe, expect, it } from 'vitest';
import dayjs from 'dayjs';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { AttendancePermissions as P } from '../../permissions';
import type { DaySwap, RosterSummary, RosterView, ShiftSwap, SwapCandidate } from './api';
import { RostersPage } from './RostersPage';
import { MyShiftSwapsPage } from './MyShiftSwapsPage';
import { DaySwapsPage } from './DaySwapsPage';

const LE = '018f0000-0000-7000-8000-0000000000c1';
const OU = '018f0000-0000-7000-8000-0000000000c2';
const ROSTER = '018f0000-0000-7000-8000-0000000000c3';
const EMP_A = '018f0000-0000-7000-8000-0000000000c4';
const EMP_B = '018f0000-0000-7000-8000-0000000000c5';
const EMP_C = '018f0000-0000-7000-8000-0000000000d7';
const SHIFT = '018f0000-0000-7000-8000-0000000000c6';
const NIGHT = '018f0000-0000-7000-8000-0000000000c7';

const summary: RosterSummary = {
  id: ROSTER,
  legalEntityId: LE,
  orgUnitId: OU,
  periodStart: '2027-02-01',
  periodEnd: '2027-02-03',
  name: 'Phân ca tháng 2',
  status: 'DRAFT',
  version: 3,
};

const view: RosterView = {
  roster: summary,
  lines: [
    { id: 'l1', employmentId: EMP_A, employeeLabel: 'NV001 – An', workDate: '2027-02-01', dayKind: 'WORK', shiftId: SHIFT, shiftCode: 'DAY', lineVersion: 1 },
    { id: 'l2', employmentId: EMP_A, employeeLabel: 'NV001 – An', workDate: '2027-02-02', dayKind: 'WORK', shiftId: SHIFT, shiftCode: 'DAY', lineVersion: 1 },
    { id: 'l3', employmentId: EMP_A, employeeLabel: 'NV001 – An', workDate: '2027-02-03', dayKind: 'OFF', lineVersion: 1 },
  ],
};

const shiftRow = (id: string, code: string, start: string, end: string) => ({
  id,
  code,
  nameVi: code,
  startTime: start,
  endTime: end,
  crossesMidnight: end < start,
  spanMinutes: 540,
  workingMinutes: 480,
  graceInMin: 0,
  graceOutMin: 0,
  punchWindowBeforeMin: 120,
  punchWindowAfterMin: 240,
  stdHours: 8,
  dayValue: 1,
  breaks: [],
  status: 'ACTIVE',
  version: 1,
});

const lookups = [
  ...['legal-entities', 'org-units', 'locations', 'job-titles', 'employee-categories'].map((p) =>
    http.get(`${API}/core/${p}`, () =>
      HttpResponse.json(
        p === 'legal-entities'
          ? [{ id: LE, code: 'LE01', current: { shortName: 'Cty A' } }]
          : p === 'org-units'
            ? [{ id: OU, code: 'OPS', nameVi: 'Vận hành', nameEn: 'Operations', legalEntityId: LE, depth: 0 }]
            : [],
      ),
    ),
  ),
  http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [], total: 0, page: 0, size: 20 })),
  http.get(`${API}/attendance/shifts`, () =>
    HttpResponse.json([shiftRow(SHIFT, 'DAY', '08:00:00', '17:00:00'), shiftRow(NIGHT, 'NIGHT', '22:00:00', '06:00:00')]),
  ),
];

describe('RostersPage', () => {
  it('lists rosters and creates one for an org unit and period', async () => {
    let body: Record<string, unknown> | undefined;
    let opened: string | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/attendance/rosters`, () => HttpResponse.json([{ ...summary, validatedAt: '2027-01-20T00:00:00Z', findingCount: 2, blockingCount: 1 }])),
      http.post(`${API}/attendance/rosters`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...view, roster: { ...summary, id: 'new-roster' } }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RostersPage onOpen={(id) => (opened = id)} />);
    expect(await screen.findByText('Phân ca tháng 2')).toBeInTheDocument();
    expect(screen.getByText('2 findings, 1 blocking')).toBeInTheDocument();
    expect(screen.getByText('Draft')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /New roster/ }));
    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('combobox', { name: 'Legal entity' }));
    await user.click(await screen.findByTitle('LE01 – Cty A'));
    await user.click(within(dialog).getByRole('combobox', { name: 'Org unit' }));
    await user.click(await screen.findByTitle('OPS – Operations'));
    const [start, end] = within(dialog).getAllByRole('textbox').filter((e) => e.getAttribute('placeholder')?.includes('date'));
    await user.type(start!, '01/03/2027');
    await user.type(end!, '14/03/2027{enter}');
    await user.type(within(dialog).getByLabelText('Name'), 'Tháng 3');
    await user.click(within(dialog).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toBeDefined());
    expect(body).toMatchObject({ legalEntityId: LE, orgUnitId: OU, periodStart: '2027-03-01', periodEnd: '2027-03-14', name: 'Tháng 3' });
    await waitFor(() => expect(opened).toBe('new-roster'));
  });

  it('edits a cell and publishes with an override reason after blocking findings', async () => {
    let lines: Record<string, unknown> | undefined;
    const publishes: Record<string, unknown>[] = [];
    server.use(
      ...lookups,
      http.get(`${API}/attendance/rosters/${ROSTER}`, () => HttpResponse.json(view)),
      http.put(`${API}/attendance/rosters/${ROSTER}/lines`, async ({ request }) => {
        lines = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(view);
      }),
      http.post(`${API}/attendance/rosters/${ROSTER}/publish`, async ({ request }) => {
        const b = (await request.json()) as Record<string, unknown>;
        publishes.push(b);
        if (!b.overrideReason) {
          return problem(422, 'roster-invalid', 'blocking', {
            findings: [{ employmentId: EMP_A, workDate: '2027-02-02', code: 'rest-between-shifts', severity: 'BLOCKING', message: 'Only 2 h' }],
          });
        }
        return HttpResponse.json({ ...view, roster: { ...summary, status: 'PUBLISHED', overrideReason: b.overrideReason } });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RostersPage rosterId={ROSTER} onOpen={() => {}} />);
    expect(await screen.findByText('NV001 – An')).toBeInTheDocument();

    // Monday becomes the night shift
    await user.click(screen.getByRole('button', { name: 'NV001 – An 01/02/2027' }));
    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('combobox', { name: 'Shift' }));
    await user.click(await screen.findByTitle('NIGHT (22:00–06:00)'));
    await user.click(within(dialog).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(lines).toBeDefined());
    expect(lines).toMatchObject({ version: 3, lines: [{ employmentId: EMP_A, workDate: '2027-02-01', dayKind: 'WORK', shiftId: NIGHT }] });

    // publish: refused with a blocking finding, then confirmed with a reason
    await user.click(screen.getByRole('button', { name: 'Publish' }));
    expect(await screen.findByText('Rest between two shifts below the minimum (12 h)')).toBeInTheDocument();
    const override = (await screen.findByText('Continue despite blocking findings?')).closest('.ant-modal-content') as HTMLElement;
    await user.type(within(override).getByLabelText('Reason'), 'Thiếu người');
    await user.click(within(override).getByRole('button', { name: 'Continue with a reason' }));
    await waitFor(() => expect(publishes).toHaveLength(2));
    expect(publishes[0]).toEqual({ version: 3 });
    expect(publishes[1]).toMatchObject({ version: 3, overrideReason: 'Thiếu người' });
  });

  it('shows the grid read-only without the update permission', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.ROSTER_VIEW))),
      http.get(`${API}/attendance/rosters/${ROSTER}`, () => HttpResponse.json(view)),
    );
    await changeLanguage('vi');
    renderPage(<RostersPage rosterId={ROSTER} onOpen={() => {}} />);
    expect(await screen.findByText('NV001 – An')).toBeInTheDocument();
    expect(screen.getAllByText('DAY')).toHaveLength(2);
    expect(screen.queryByRole('button', { name: 'Công bố' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'NV001 – An 01/02/2027' })).not.toBeInTheDocument();
  });
});

describe('MyShiftSwapsPage', () => {
  const day = dayjs().add(10, 'day');
  const iso = day.format('YYYY-MM-DD');
  const incoming: ShiftSwap = {
    id: 'sw1',
    rosterId: ROSTER,
    requesterEmploymentId: EMP_B,
    requesterLabel: 'Bình',
    requesterDate: iso,
    partnerEmploymentId: EMP_A,
    partnerLabel: 'An',
    partnerDate: iso,
    reasonText: 'Việc nhà',
    status: 'PENDING_PARTNER',
    createdAt: '2026-12-20T00:00:00Z',
    version: 0,
    myRole: 'PARTNER',
  };

  it('accepts a colleague request and asks a colleague for a swap', async () => {
    let accepted = false;
    let body: Record<string, unknown> | undefined;
    // D-ta-dev1-09 (b): colleagues come by display name only; one without a name gets a neutral label, not an id
    const candidates: SwapCandidate[] = [
      { employmentId: EMP_B, displayName: 'Bình', workDate: iso, dayKind: 'WORK', shiftCode: 'NIGHT' },
      { employmentId: EMP_C, displayName: null, workDate: iso, dayKind: 'OFF' },
    ];
    server.use(
      http.get(`${API}/attendance/me/shift-swaps`, () => HttpResponse.json([incoming])),
      http.post(`${API}/attendance/me/shift-swaps/sw1/accept`, () => {
        accepted = true;
        return HttpResponse.json({ ...incoming, status: 'PENDING_APPROVAL' });
      }),
      http.get(`${API}/attendance/me/shift-swaps/candidates`, () => HttpResponse.json(candidates)),
      http.post(`${API}/attendance/me/shift-swaps`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...incoming, id: 'sw2', myRole: 'REQUESTER' }, { status: 201 });
      }),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<MyShiftSwapsPage />);
    expect(await screen.findByText('Bình')).toBeInTheDocument();
    expect(screen.getByText('Chờ đồng nghiệp')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Đồng ý' }));
    await waitFor(() => expect(accepted).toBe(true));

    await user.click(screen.getByRole('button', { name: /Đề nghị đổi ca/ }));
    const dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByLabelText('Ngày ca của tôi (nhường)'), `${day.format('DD/MM/YYYY')}{enter}`);
    // the colleague's date follows; the colleagues of that day are offered
    await user.click(within(dialog).getByRole('combobox', { name: 'Đồng nghiệp' }));
    expect(await screen.findByTitle(/^Đồng nghiệp \(chưa có tên\) · /)).toBeInTheDocument();
    expect(screen.queryByTitle(new RegExp(EMP_C.slice(-8)))).not.toBeInTheDocument();
    await user.click(await screen.findByTitle('Bình · NIGHT'));
    await user.type(within(dialog).getByLabelText('Lý do'), 'Đi khám bệnh');
    await user.click(within(dialog).getByRole('button', { name: 'Gửi đề nghị' }));
    await waitFor(() => expect(body).toBeDefined());
    expect(body).toEqual({ requesterDate: iso, partnerDate: iso, partnerEmploymentId: EMP_B, reason: 'Đi khám bệnh' });
  });
});

describe('DaySwapsPage', () => {
  it('lists the day swaps of a legal entity and cancels one with a reason', async () => {
    const swap: DaySwap = {
      id: 'ds1',
      legalEntityId: LE,
      offDate: `${dayjs().year()}-04-30`,
      workDate: `${dayjs().year()}-04-24`,
      nameVi: 'Hoán đổi 30/4',
      nameEn: 'Swap 30 April',
      reasonText: 'Nghỉ liền',
      status: 'ACTIVE',
      version: 0,
    };
    let cancel: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/attendance/day-swaps`, () => HttpResponse.json([swap])),
      http.post(`${API}/attendance/day-swaps/ds1/cancel`, async ({ request }) => {
        cancel = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...swap, status: 'CANCELLED', cancelReason: 'x' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<DaySwapsPage />);
    expect(await screen.findByText('Choose a legal entity to see its day swaps')).toBeInTheDocument();
    await user.click(screen.getByRole('combobox', { name: 'Legal entity' }));
    await user.click(await screen.findByTitle('LE01 – Cty A'));
    expect(await screen.findByText('Swap 30 April')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Cancel' }));
    const dialog = await screen.findByRole('dialog', { name: 'Cancel day swap' });
    await user.type(within(dialog).getByLabelText('Reason'), 'Đổi kế hoạch');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(cancel).toEqual({ reason: 'Đổi kế hoạch', version: 0 }));
  });
});

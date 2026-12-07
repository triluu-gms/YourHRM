import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { PayCalendar, PayGroup } from './api';
import { PayGroupsPage } from './PayGroupsPage';
import { PayGroupDetailPage } from './PayGroupDetailPage';
import { AssignmentsPage } from './AssignmentsPage';

const LE = '018f0000-0000-7000-8000-0000000003a1';
const G1 = '018f0000-0000-7000-8000-0000000003b1';
const E1 = '018f0000-0000-7000-8000-0000000003c1';

const group: PayGroup = {
  id: G1,
  code: 'VP_HN',
  nameVi: 'Văn phòng Hà Nội',
  nameEn: 'Hanoi office',
  legalEntityId: LE,
  frequency: 'MONTHLY',
  periodStartDay: 1,
  attendanceCutoffDay: null,
  otCutoffDay: null,
  payDay: 5,
  payDayMonthOffset: 1,
  attCloseOffsetWd: 2,
  approvalOffsetWd: 5,
  stdDayMethod: 'FIXED_DAYS',
  stdDayValue: 26,
  confidential: false,
  status: 'ACTIVE',
  version: 3,
  structureLocked: false,
};

const calendar: PayCalendar = {
  id: 'cal1',
  payGroupId: G1,
  calendarYear: new Date().getFullYear(),
  status: 'DRAFT',
  version: 1,
  warnings: ['no-holiday-calendar'],
  periods: [
    {
      id: 'p1',
      periodMonth: `${new Date().getFullYear()}-01-01`,
      periodStart: `${new Date().getFullYear()}-01-01`,
      periodEnd: `${new Date().getFullYear()}-01-31`,
      payDate: `${new Date().getFullYear()}-02-05`,
      stdDayMethod: 'FIXED_DAYS',
      stdDayValue: 26,
      status: 'OPEN',
      usedByRun: false,
      warnings: [],
    },
  ],
};

const lookups = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { legalNameVi: 'Công ty A', shortName: 'Cty A' } }])),
  http.get(`${API}/core/legal-entities/${LE}/bank-accounts`, () => HttpResponse.json([])),
];

async function pickOption(title: string, user: ReturnType<typeof userEvent.setup>) {
  const option = await waitFor(() => {
    const el = document.querySelector(`.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`);
    expect(el).not.toBeNull();
    return el as HTMLElement;
  });
  await user.click(option);
}

describe('PayGroupsPage', () => {
  it('lists the pay groups and creates one with the default cycle', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pay-groups`, () => HttpResponse.json([group])),
      http.post(`${API}/payroll/pay-groups`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...group, id: 'new', code: 'NHA_MAY' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PayGroupsPage />);
    expect(await screen.findByText('VP_HN')).toBeInTheDocument();
    expect(await screen.findByText('LE01 – Cty A')).toBeInTheDocument();
    expect(screen.getByText('Day 5, next month')).toBeInTheDocument();
    expect(screen.getByText('Fixed number of days (26)')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /New pay group/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Code'), 'nha_may');
    await user.click(within(drawer).getByLabelText('Legal entity'));
    await pickOption('LE01 – Cty A', user);
    await user.type(within(drawer).getByLabelText('Name (VI)'), 'Nhà máy');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toMatchObject({
        code: 'NHA_MAY',
        nameVi: 'Nhà máy',
        legalEntityId: LE,
        frequency: 'MONTHLY',
        periodStartDay: 1,
        payDay: 5,
        payDayMonthOffset: 1,
        attCloseOffsetWd: 2,
        approvalOffsetWd: 5,
        stdDayMethod: 'FIXED_DAYS',
        stdDayValue: 26,
        confidential: false,
      }),
    );
  });

  it('hides the create action without the update permission', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.PAYGROUP_VIEW))),
      http.get(`${API}/payroll/pay-groups`, () => HttpResponse.json([group])),
    );
    await changeLanguage('en');
    renderPage(<PayGroupsPage />);
    expect(await screen.findByText('VP_HN')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New pay group/ })).not.toBeInTheDocument();
  });
});

describe('PayGroupDetailPage', () => {
  const handlers = (calendars: PayCalendar[]) => [
    ...lookups,
    http.get(`${API}/payroll/pay-groups/${G1}`, () => HttpResponse.json(group)),
    http.get(`${API}/payroll/pay-groups/${G1}/calendars`, () => HttpResponse.json(calendars)),
  ];

  it('shows the draft calendar with its warnings and publishes it', async () => {
    let published = false;
    const year = new Date().getFullYear();
    server.use(
      ...handlers([calendar]),
      http.post(`${API}/payroll/pay-groups/${G1}/calendars/${year}/publish`, () => {
        published = true;
        return HttpResponse.json({ ...calendar, status: 'PUBLISHED', publishedAt: '2026-12-04T03:00:00Z' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PayGroupDetailPage payGroupId={G1} />);
    expect(await screen.findByText(/no holiday calendar/)).toBeInTheDocument();
    expect(screen.getByText(`05/02/${year}`)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Publish' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(published).toBe(true));
  });

  it('offers to generate a missing calendar but not to publish without the publish permission', async () => {
    server.use(...handlers([]), http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.PAYGROUP_VIEW, P.PAYGROUP_UPDATE))));
    await changeLanguage('en');
    renderPage(<PayGroupDetailPage payGroupId={G1} />);
    expect(await screen.findByText(/Click "Generate" to create a draft/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Generate' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Publish' })).not.toBeInTheDocument();
  });
});

describe('AssignmentsPage', () => {
  it('applies the rules to a legal entity and reports employees without a matching rule', async () => {
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pay-groups`, () => HttpResponse.json([group])),
      http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [], total: 0, page: 0, size: 20 })),
      http.get(`${API}/payroll/pay-group-assignments/unassigned`, () =>
        HttpResponse.json([{ employmentId: E1, legalEntityId: LE, employeeNo: 'NV001', fullName: 'Nguyễn Văn A', status: 'ACTIVE', hireDate: '2026-10-01' }]),
      ),
      http.post(`${API}/payroll/pay-group-assignments/apply-rules`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({
          asOf: '2026-11-10',
          assigned: [{ employmentId: E1, outcome: 'NO_MATCHING_RULE', changed: [] }],
          unmatched: [{ employmentId: E1, legalEntityId: LE, employeeNo: 'NV001', fullName: 'Nguyễn Văn A', status: 'ACTIVE' }],
        });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AssignmentsPage />);
    expect(await screen.findByText('Nguyễn Văn A')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Apply rules' })).toBeDisabled();
    await user.click(screen.getByRole('combobox', { name: 'Legal entity' }));
    await pickOption('LE01 – Cty A', user);
    await user.click(screen.getByRole('button', { name: 'Apply rules' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toMatchObject({ legalEntityId: LE }));
    const modal = await screen.findByRole('dialog');
    expect(within(modal).getByText('No matching rule: 1')).toBeInTheDocument();
    expect(within(modal).getByText(/1 employee matches no rule/)).toBeInTheDocument();
  });
});

import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { EmployeeProfile } from '../../common';
import type { AssignmentLineView } from './api';
import { AssignmentLinesCard } from './AssignmentLinesCard';

const EMP = '018f0000-0000-7000-8000-0000000000e1';
const PERSON = '018f0000-0000-7000-8000-0000000000e2';
const LE = '018f0000-0000-7000-8000-0000000000e3';
const LE2 = '018f0000-0000-7000-8000-0000000000e9';
const OU = '018f0000-0000-7000-8000-0000000000e4';
const OU2 = '018f0000-0000-7000-8000-0000000000ea';
const KEY = '018f0000-0000-7000-8000-0000000000e5';

const profile: EmployeeProfile = {
  employment: { employmentId: EMP, employeeNo: 'NV0001', status: 'ACTIVE', hireDate: '2025-03-01', legalEntityId: LE },
  person: { id: PERSON, fullName: 'Nguyễn Văn An', ethnicityRecorded: false, religionRecorded: false, anonymised: false, version: 1 },
  otherEmployments: [],
  primaryAssignment: null,
  tabs: {},
  asOf: '2026-11-11',
};
const props = { employmentId: EMP, personId: PERSON, profile };

const line: AssignmentLineView = {
  assignmentKey: KEY,
  assignmentType: 'CONCURRENT',
  homeLegalEntityId: LE,
  hostLegalEntityId: LE,
  payingLegalEntityId: LE,
  costRecharge: false,
  allowanceComponentCode: 'ALW_KN',
  allowanceAmount: 2000000,
  allowanceCurrencyCode: 'VND',
  allowanceVisible: true,
  versions: [
    {
      id: 'v1',
      assignmentKey: KEY,
      employmentId: EMP,
      assignmentType: 'CONCURRENT',
      legalEntityId: LE,
      orgUnitId: OU,
      costSplit: [],
      fte: 0.5,
      validFrom: '2026-01-01',
      decisionNo: 'QD-01',
    },
  ],
};

const lookups = [
  http.get(`${API}/core/legal-entities`, () =>
    HttpResponse.json([
      { id: LE, code: 'LE1', name: 'Công ty A', status: 'ACTIVE' },
      { id: LE2, code: 'LE2', name: 'Công ty B', status: 'ACTIVE' },
    ]),
  ),
  http.get(`${API}/core/org-units`, () =>
    HttpResponse.json([
      { id: OU, code: 'OU1', nameVi: 'Phòng A', legalEntityId: LE, depth: 0 },
      { id: OU2, code: 'OU2', nameVi: 'Phòng B', legalEntityId: LE2, depth: 0 },
    ]),
  ),
  ...['job-titles', 'locations', 'grade-structures', 'cost-centres', 'employee-categories'].map((p) =>
    http.get(`${API}/core/${p}`, () => HttpResponse.json([])),
  ),
  http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [], total: 0, page: 0, size: 20 })),
];

describe('AssignmentLinesCard (BR-PPL-033/034)', () => {
  it('lists a concurrent line with its allowance and ends it with a reason', async () => {
    let ended: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/people/employments/${EMP}/assignment-lines`, () => HttpResponse.json([line])),
      http.post(`${API}/people/employments/${EMP}/assignment-lines/${KEY}/end`, async ({ request }) => {
        ended = await request.json();
        return HttpResponse.json(line.versions[0]);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AssignmentLinesCard {...props} />);

    expect(await screen.findByText('Concurrent')).toBeInTheDocument();
    expect(screen.getByText(/ALW_KN/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'End' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByRole('textbox', { name: /Reason/ }), 'Role closed');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(ended).toMatchObject({ reason: 'Role closed' }));
    expect((ended as { lastDay: string }).lastDay).toMatch(/^\d{4}-\d{2}-\d{2}$/);
  }, 30_000);

  it('changes the concurrent allowance', async () => {
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/people/employments/${EMP}/assignment-lines`, () => HttpResponse.json([line])),
      http.put(`${API}/people/employments/${EMP}/assignment-lines/${KEY}/allowance`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(line);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AssignmentLinesCard {...props} />);

    await user.click(await screen.findByRole('button', { name: 'Allowance' }));
    const drawer = await screen.findByRole('dialog');
    const amount = within(drawer).getByRole('spinbutton', { name: /Monthly amount/ });
    await user.clear(amount);
    await user.type(amount, '3000000');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ componentCode: 'ALW_KN', amount: 3000000 }));
  }, 30_000);

  it('requests a new concurrent position with the attributes and shows the approval state', async () => {
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/people/employments/${EMP}/assignment-lines`, () => HttpResponse.json([])),
      http.post(`${API}/people/employments/${EMP}/assignments/concurrent`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ requestId: 'r1', status: 'PENDING_APPROVAL', warnings: [] });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AssignmentLinesCard {...props} />);

    expect(await screen.findByText('No concurrent position or secondment.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Add concurrent position/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('combobox', { name: /Org unit/ }));
    await user.click(await screen.findByTitle('OU1 – Phòng A'));
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));

    await waitFor(() =>
      expect(body).toMatchObject({ assignmentKey: null, attributes: { orgUnitId: OU, fte: 0.5 }, allowanceAmount: null }),
    );
    expect((await screen.findAllByText('Submitted for approval')).length).toBeGreaterThan(0);
  }, 30_000);

  it('requests a secondment to a host legal entity', async () => {
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/people/employments/${EMP}/assignment-lines`, () => HttpResponse.json([])),
      http.post(`${API}/people/employments/${EMP}/assignments/secondments`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ requestId: 'r2', status: 'PENDING_APPROVAL', warnings: [] });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AssignmentLinesCard {...props} />);

    await user.click(await screen.findByRole('button', { name: /Add secondment/ }));
    const drawer = await screen.findByRole('dialog');
    const end = within(drawer).getByRole('textbox', { name: /^End date/ });
    await user.click(end);
    await user.type(end, '31/12/2027{enter}');
    await user.click(within(drawer).getByRole('combobox', { name: /Host legal entity/ }));
    await user.click(await screen.findByTitle(/LE2/));
    await user.click(within(drawer).getByRole('combobox', { name: /Org unit/ }));
    await user.click(await screen.findByTitle('OU2 – Phòng B'));
    await user.click(within(drawer).getByRole('checkbox', { name: 'Cost recharge' }));
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));

    await waitFor(() =>
      expect(body).toMatchObject({
        endDate: '2027-12-31',
        hostLegalEntityId: LE2,
        payingLegalEntityId: LE,
        costRecharge: true,
        attributes: { orgUnitId: OU2 },
      }),
    );
  }, 30_000);
});

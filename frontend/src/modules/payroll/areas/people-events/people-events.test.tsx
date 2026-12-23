import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { Intake } from './api';
import { PeopleEventsPage } from './PeopleEventsPage';

const LE = '018f0000-0000-7000-8000-000000000ea1';

const pending: Intake = {
  id: 'i1',
  eventType: 'people.RewardApproved',
  sourceKey: 'reward:1',
  legalEntityId: LE,
  targetMonth: '2027-01-01',
  amount: 2000000,
  referenceNo: 'QĐ-KT-01',
  status: 'NEEDS_REVIEW',
  message: 'Component THUONG is not active',
  attempts: 1,
  employeeNo: 'NV001',
  fullName: 'Nguyễn Văn A',
  createdAt: '2026-12-20T03:00:00Z',
  updatedAt: '2026-12-20T03:00:00Z',
  version: 0,
};

const lookups = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { shortName: 'Cty A' } }])),
  http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [], total: 0 })),
];

describe('PeopleEventsPage', () => {
  it('lists the events, retries one and ignores one with a reason', async () => {
    let retried = false;
    let ignored: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/people-events`, () => HttpResponse.json([pending, { ...pending, id: 'i2', eventType: 'people.ExpenseReimbursementApproved', status: 'APPLIED', appliedKind: 'VARIABLE_INPUT', message: null }])),
      http.post(`${API}/payroll/people-events/i1/retry`, () => {
        retried = true;
        return HttpResponse.json({ intake: { ...pending, status: 'APPLIED' }, inputs: [] });
      }),
      http.post(`${API}/payroll/people-events/i1/ignore`, async ({ request }) => {
        ignored = await request.json();
        return HttpResponse.json({ intake: { ...pending, status: 'IGNORED' }, inputs: [] });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PeopleEventsPage />);
    expect(await screen.findByText('Needs C&B review')).toBeInTheDocument();
    expect(screen.getByText('Pay input')).toBeInTheDocument();
    expect(screen.getByText('Expense reimbursement')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(retried).toBe(true));
    await user.click(screen.getByRole('button', { name: 'Ignore' }));
    const dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByLabelText('Reason to ignore'), 'paid manually');
    await user.click(within(dialog).getByRole('button', { name: 'Ignore' }));
    await waitFor(() => expect(ignored).toEqual({ reason: 'paid manually' }));
  }, 30_000);

  it('offers no action with the view permission only', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.PEOPLE_EVENT_VIEW))),
      http.get(`${API}/payroll/people-events`, () => HttpResponse.json([pending])),
    );
    await changeLanguage('en');
    renderPage(<PeopleEventsPage />);
    expect(await screen.findByText('QĐ-KT-01')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Retry' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Retry pending events/ })).not.toBeInTheDocument();
  });
});

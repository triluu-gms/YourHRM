import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { ToilBalance, ToilTxn } from './api';
import { ToilPage } from './ToilPage';

const EMP = '018f0000-0000-7000-8000-0000000000e1';

const balance: ToilBalance = {
  employmentId: EMP,
  asOf: '2027-01-15',
  availableMin: 360,
  availableDays: 0.75,
  minutesPerDay: 480,
  allowed: true,
  policySetId: 's1',
  lots: [{ workDate: '2027-01-05', category: 'OT-WD', remainingMin: 360, remainingOtMin: 180, expiresOn: '2027-02-28' }],
};

const ledger: ToilTxn[] = [
  {
    id: 't1',
    employmentId: EMP,
    lotWorkDate: '2027-01-05',
    category: 'OT-WD',
    txnType: 'EARN',
    quantityMin: 360,
    otMinutes: 180,
    txnDate: '2027-01-05',
    expiresOn: '2027-02-28',
    action: null,
    leaveRequestId: null,
    reason: null,
  },
];

const lookups = [
  http.get(`${API}/people/employees`, () =>
    HttpResponse.json({ items: [{ employmentId: EMP, personId: 'p1', employeeNo: 'NV0001', fullName: 'Nguyễn Văn An', status: 'ACTIVE' }], total: 1, page: 0, size: 20 }),
  ),
];

describe('ToilPage', () => {
  it('shows the balance, lots and ledger of the employee', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/attendance/employments/${EMP}/toil`, () => HttpResponse.json(balance)),
      http.get(`${API}/attendance/employments/${EMP}/toil-ledger`, () => HttpResponse.json(ledger)),
    );
    await changeLanguage('vi');
    renderPage(<ToilPage employmentId={EMP} onEmploymentChange={() => undefined} />);
    expect(await screen.findByText('6 giờ (0.75 ngày)')).toBeInTheDocument();
    expect(screen.getByText('Một ngày nghỉ bù = 8 giờ')).toBeInTheDocument();
    expect(await screen.findByText('Ghi có')).toBeInTheDocument();
    expect(screen.getAllByText('OT-WD').length).toBeGreaterThan(0);
  });

  it('asks for a reason before an adjustment and posts it', async () => {
    let posted: unknown = null;
    server.use(
      ...lookups,
      http.get(`${API}/attendance/employments/${EMP}/toil`, () => HttpResponse.json(balance)),
      http.get(`${API}/attendance/employments/${EMP}/toil-ledger`, () => HttpResponse.json(ledger)),
      http.post(`${API}/attendance/employments/${EMP}/toil-adjustments`, async ({ request }) => {
        posted = await request.json();
        return HttpResponse.json({ ...balance, availableMin: 300 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ToilPage employmentId={EMP} onEmploymentChange={() => undefined} />);
    await user.click(await screen.findByRole('button', { name: 'Adjust' }));
    const dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByLabelText('Minutes (+ add, − deduct)'), '-60');
    await user.click(within(dialog).getByRole('button', { name: 'OK' }));
    expect(await within(dialog).findByText('Required')).toBeInTheDocument();
    await user.type(within(dialog).getByLabelText('Reason'), 'Taken outside the system');
    await user.click(within(dialog).getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(posted).toEqual({ minutes: -60, reason: 'Taken outside the system' }));
  });

  it('asks to pick an employee first', async () => {
    server.use(...lookups);
    await changeLanguage('en');
    renderPage(<ToilPage onEmploymentChange={() => undefined} />);
    expect(await screen.findByText('Select an employee to see the TOIL balance.')).toBeInTheDocument();
  });
});

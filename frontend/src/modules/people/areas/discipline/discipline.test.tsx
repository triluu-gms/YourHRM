import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { CaseView, RewardView } from './api';
import { DisciplineCasesPage, RewardsPage } from './DisciplinePages';

const EMP = '018f0000-0000-7000-8000-0000000000e1';

const kase: CaseView = {
  id: '018f0000-0000-7000-8000-0000000000c1',
  employmentId: EMP,
  employeeNo: 'NV0001',
  employeeName: 'Nguyễn Văn An',
  violationDate: '2026-12-01',
  violationCategory: 'GENERAL',
  limitationDeadline: '2027-06-01',
  sanctionCode: 'EXTEND_RAISE',
  decisionNo: 'QĐ-01',
  expungeDate: '2027-06-10',
  status: 'DECIDED',
  version: 3,
};

const reward = (over: Partial<RewardView> = {}): RewardView => ({
  id: '018f0000-0000-7000-8000-0000000000d1',
  employmentId: EMP,
  employeeNo: 'NV0001',
  employeeName: 'Nguyễn Văn An',
  rewardType: 'CASH',
  rewardLevel: 'COMPANY',
  title: 'Lao động xuất sắc',
  amount: null,
  amountMasked: true,
  currencyCode: 'VND',
  taxable: true,
  targetPayMonth: '2027-01-01',
  status: 'DRAFT',
  version: 0,
  ...over,
});

describe('DisciplineCasesPage', () => {
  it('lists cases with sanction, limitation and expungement', async () => {
    server.use(http.get(`${API}/people/discipline-cases`, () => HttpResponse.json([kase])));
    await changeLanguage('en');
    renderPage(<DisciplineCasesPage />);
    expect(await screen.findByText('Extended raise period')).toBeInTheDocument();
    expect(screen.getByText('Decided')).toBeInTheDocument();
    expect(screen.getByText('01/06/2027')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: '01/12/2026' })).toHaveAttribute('href', `/people/discipline/${kase.id}`);
  });
});

describe('RewardsPage', () => {
  it('hides a masked amount and submits a draft for approval', async () => {
    let submitted: unknown;
    server.use(
      http.get(`${API}/people/rewards`, () => HttpResponse.json([reward()])),
      http.post(`${API}/people/rewards/${reward().id}/submit`, async ({ request }) => {
        submitted = await request.json();
        return HttpResponse.json(reward({ status: 'PENDING_APPROVAL' }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RewardsPage />);
    expect(await screen.findByText('Lao động xuất sắc')).toBeInTheDocument();
    expect(screen.getByText('Hidden')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Submit for approval' }));
    await waitFor(() => expect(submitted).toEqual({ version: 0 }));
  });

  it('cancels a draft reward proposal', async () => {
    let cancelled: unknown;
    server.use(
      http.get(`${API}/people/rewards`, () => HttpResponse.json([reward()])),
      http.post(`${API}/people/rewards/${reward().id}/cancel`, async ({ request }) => {
        cancelled = await request.json();
        return HttpResponse.json(reward({ status: 'CANCELLED' }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RewardsPage />);
    await user.click(await screen.findByRole('button', { name: 'Cancel' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(cancelled).toEqual({ reason: null, version: 0 }));
  });
});

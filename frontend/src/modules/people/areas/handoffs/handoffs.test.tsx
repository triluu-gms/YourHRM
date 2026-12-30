import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { Handoff } from './api';
import { HireHandoffsPage, toAcceptBody } from './HireHandoffsPage';

const HIRE = '018f0000-0000-7000-8000-0000000000d1';

const handoff: Handoff = {
  hireId: HIRE,
  handoffType: 'NEW_HIRE',
  legalEntityId: '018f0000-0000-7000-8000-0000000000d2',
  fullName: 'Phạm Thị Hoa',
  startDate: '2027-01-15',
  assignment: { contractTypeCode: 'INDEFINITE' },
  workPermitRequired: false,
  availableGroups: ['PERSON_P3', 'COMPENSATION'],
  amendSeq: 0,
  needsReview: false,
  status: 'RECEIVED',
  receivedAt: '2026-12-30T01:00:00Z',
  version: 0,
};

describe('HireHandoffsPage (BR-PPL-050..053)', () => {
  it('lists waiting hand-offs and accepts one with the defaults of the offer', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/people/hire-handoffs`, () => HttpResponse.json([handoff])),
      http.post(`${API}/people/hire-handoffs/${HIRE}/accept`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({
          handoff: { ...handoff, status: 'PROCESSED' },
          hire: { employmentId: 'e1', employeeNo: 'NV0099', status: 'PENDING_APPROVAL', missingData: [] },
          packagePulled: true,
        });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<HireHandoffsPage />);
    expect(await screen.findByText('Phạm Thị Hoa')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Accept' }));
    expect(await screen.findByText(/From the offer: start 15\/01\/2027, contract INDEFINITE/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Accept and create employee' }));
    await waitFor(() => expect(body).toEqual({ workerCategoryCode: 'EMPLOYEE' }));
  });

  it('rejects a hand-off with a reason', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/people/hire-handoffs`, () => HttpResponse.json([handoff])),
      http.post(`${API}/people/hire-handoffs/${HIRE}/reject`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...handoff, status: 'REJECTED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<HireHandoffsPage />);
    await user.click(await screen.findByRole('button', { name: 'Reject' }));
    await user.click(screen.getByRole('combobox', { name: 'Reason' }));
    await user.click(await screen.findByTitle('Duplicate person'));
    await user.type(screen.getByLabelText('Details'), 'Đã có hồ sơ');
    await user.click(screen.getAllByRole('button', { name: 'Reject' }).at(-1)!);
    await waitFor(() => expect(body).toEqual({ reasonCode: 'DUPLICATE_PERSON', reason: 'Đã có hồ sơ' }));
  });

  it('maps the drawer values to the accept body', () => {
    expect(
      toAcceptBody({ nationalId: '001196000301', baseSalaryAmount: 12000000, payBasis: 'NET', agreedNetAmount: 10000000 }),
    ).toEqual({
      nationalIdType: 'CCCD',
      nationalId: '001196000301',
      salary: { payBasis: 'NET', baseSalaryAmount: 12000000, agreedNetAmount: 10000000 },
    });
  });
});

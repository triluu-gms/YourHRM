import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { ApiProblem } from '@/shared/api';
import type { Handoff } from './api';
import { HireHandoffsPage, problemField, toAcceptBody, toTransferBody, transferInitial } from './HireHandoffsPage';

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
          bankCreated: false,
          warnings: [{ code: 'handoff-bank-skipped', reason: 'unknown-bank' }],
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
    // PPL-P2C-13: the skipped bank account is reported, without the number
    expect(await screen.findByText(/bank account from Recruitment was not recorded \(unknown-bank\)/)).toBeInTheDocument();
  });

  it('closes a review only with a note (PPL-P2C-09)', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/people/hire-handoffs`, () =>
        HttpResponse.json([{ ...handoff, status: 'PROCESSED', needsReview: true, reviewNote: 'Recruitment withdrew' }]),
      ),
      http.post(`${API}/people/hire-handoffs/${HIRE}/review-done`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...handoff, status: 'PROCESSED', needsReview: false });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<HireHandoffsPage />);
    await user.click(await screen.findByRole('button', { name: 'Change applied' }));
    expect(await screen.findByText('Recruitment withdrew')).toBeInTheDocument();
    await user.click(screen.getAllByRole('button', { name: 'Change applied' }).at(-1)!);
    expect(body).toBeUndefined();
    await user.type(screen.getByLabelText('What was done'), 'Đã hủy tuyển');
    await user.click(screen.getAllByRole('button', { name: 'Change applied' }).at(-1)!);
    await waitFor(() => expect(body).toEqual({ resolution: 'Đã hủy tuyển' }));
  });

  it('maps a wrong hand-off code to its drawer field (PPL-P2C-12)', () => {
    const e = new ApiProblem({ status: 422, code: 'unknown-code', field: 'person.genderCode' });
    expect(problemField(e)).toBe('genderCode');
    expect(problemField(new ApiProblem({ status: 422, code: 'x' }))).toBeUndefined();
    expect(toAcceptBody({ genderCode: 'F', nationalityCode: 'VN' })).toEqual({ genderCode: 'F', nationalityCode: 'VN' });
  });

  it('prefills an internal transfer from the hand-off (PPL-P2C-10)', () => {
    const prefill = {
      employmentId: 'e1',
      reasonCode: 'TRANSFER',
      effectiveDate: '2027-02-01',
      assignment: { orgUnitId: 'u2', locationId: 'l1', positionId: 'p1', fte: 1 },
      compensation: { salaryBasis: 'GROSS', baseSalaryAmount: 30000000 },
    };
    const v = transferInitial(prefill);
    expect(v.effectiveDate?.format('YYYY-MM-DD')).toBe('2027-02-01');
    expect(toTransferBody(v, prefill)).toEqual({
      effectiveDate: '2027-02-01',
      assignment: {
        orgUnitId: 'u2',
        locationId: 'l1',
        jobTitleId: null,
        gradeId: null,
        managerEmploymentId: null,
        positionId: 'p1',
        fte: 1,
      },
      salary: { payBasis: 'GROSS', baseSalaryAmount: 30000000 },
    });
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

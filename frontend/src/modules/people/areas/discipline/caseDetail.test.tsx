import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { CaseView, SuspensionView } from './api';
import { CaseDetailPage } from './CaseDetailPage';

const EMP = '018f0000-0000-7000-8000-0000000000e1';
const CASE = '018f0000-0000-7000-8000-0000000000c1';

const kase = (over: Partial<CaseView> = {}): CaseView => ({
  id: CASE,
  employmentId: EMP,
  employeeNo: 'NV0001',
  employeeName: 'Nguyễn Văn An',
  violationDate: '2026-12-01',
  violationCategory: 'GENERAL',
  ruleReference: 'Điều 12 NQLĐ',
  description: 'Late three times',
  limitationDeadline: '2027-06-01',
  attendees: [],
  status: 'OPEN',
  version: 1,
  ...over,
});

const suspension: SuspensionView = {
  id: '018f0000-0000-7000-8000-0000000000f1',
  employmentId: EMP,
  employeeNo: 'NV-001',
  employeeName: 'Nguyễn An',
  caseId: CASE,
  fromDate: '2026-12-10',
  toDate: '2026-12-20',
  days: 11,
  specialCase: false,
  advancePct: 50,
  reason: 'Investigation',
  decisionNo: 'QĐ-TĐC-01',
  status: 'ACTIVE',
  version: 0,
};

function mockCase(c: CaseView, suspensions: SuspensionView[] = []) {
  server.use(
    http.get(`${API}/people/discipline-cases/${CASE}`, () => HttpResponse.json(c)),
    http.get(`${API}/people/employments/${EMP}/work-suspensions`, () => HttpResponse.json(suspensions)),
    http.get(`${API}/people/employments/${EMP}/liabilities`, () => HttpResponse.json([])),
  );
}

async function pickDate(user: ReturnType<typeof userEvent.setup>, input: HTMLElement, value: string) {
  await user.click(input);
  await user.type(input, `${value}{Enter}`);
}

describe('CaseDetailPage', () => {
  it('records the hearing with the employee and the union representative', async () => {
    let body: unknown;
    mockCase(kase());
    server.use(
      http.post(`${API}/people/discipline-cases/${CASE}/hearing`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(kase({ status: 'HEARING', version: 2 }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CaseDetailPage caseId={CASE} />);
    expect(await screen.findByText(/Discipline case – NV0001/)).toBeInTheDocument();
    expect(screen.getByText('Case opened')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Propose the sanction' })).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Record the hearing' }));
    const drawer = await screen.findByRole('dialog');
    await pickDate(user, within(drawer).getByLabelText('Hearing date'), '15/12/2026');
    await user.type(within(drawer).getByLabelText('Hearing place'), 'Room A');
    const names = within(drawer).getAllByLabelText('Full name');
    await user.type(names[1]!, 'Trần Thị Công Đoàn');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toMatchObject({
        hearingDate: '2026-12-15',
        hearingLocation: 'Room A',
        unionRepresentativeNote: null,
        attendees: [
          { role: 'EMPLOYEE', fullName: 'Nguyễn Văn An', employmentId: EMP },
          { role: 'UNION_REP', fullName: 'Trần Thị Công Đoàn' },
        ],
        version: 1,
      }),
    );
  });

  it('proposes an extended raise period for approval', async () => {
    let body: unknown;
    mockCase(kase({ status: 'HEARING', hearingDate: '2026-12-15', version: 2 }));
    server.use(
      http.post(`${API}/people/discipline-cases/${CASE}/proposal`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(kase({ status: 'PENDING_APPROVAL', version: 3 }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CaseDetailPage caseId={CASE} />);
    await user.click(await screen.findByRole('button', { name: 'Propose the sanction' }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('combobox', { name: 'Sanction' }));
    await user.click(await screen.findByTitle('Extended raise period'));
    await user.type(await within(drawer).findByLabelText('Extension (months)'), '3');
    await user.type(within(drawer).getByLabelText('Signatory'), 'Lê Giám Đốc');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toMatchObject({
        sanctionCode: 'EXTEND_RAISE',
        sanctionMonths: 3,
        limitationExtendedTo: null,
        signatoryName: 'Lê Giám Đốc',
        version: 2,
      }),
    );
  });

  it('cancels an open case with its reason', async () => {
    let body: unknown;
    mockCase(kase());
    server.use(
      http.post(`${API}/people/discipline-cases/${CASE}/cancel`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(kase({ status: 'CANCELLED', version: 2 }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CaseDetailPage caseId={CASE} />);
    await user.click(await screen.findByRole('button', { name: 'Cancel the case' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Reason for cancelling'), 'Not a violation');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Not a violation', version: 1 }));
  });

  it('offers early expungement of a decided extended raise period', async () => {
    let body: unknown;
    mockCase(
      kase({
        status: 'DECIDED',
        sanctionCode: 'EXTEND_RAISE',
        sanctionMonths: 6,
        sanctionFrom: '2026-01-01',
        sanctionTo: '2026-07-01',
        decisionNo: 'QĐ-KL-01',
        decisionId: '018f0000-0000-7000-8000-0000000000d9',
        expungeDate: '2027-01-01',
        version: 4,
      }),
    );
    server.use(
      http.post(`${API}/people/discipline-cases/${CASE}/expunge`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(kase({ status: 'EXPUNGED', version: 5 }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CaseDetailPage caseId={CASE} />);
    expect(await screen.findByText('QĐ-KL-01')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Record the hearing' })).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Expunge early' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Reason for early expungement'), 'Good conduct');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Good conduct', version: 4 }));
  });

  it('suspends work for the case and ends an active suspension', async () => {
    let created: unknown;
    let ended: unknown;
    mockCase(kase({ status: 'HEARING' }), [suspension]);
    server.use(
      http.post(`${API}/people/work-suspensions`, async ({ request }) => {
        created = await request.json();
        return HttpResponse.json(suspension, { status: 201 });
      }),
      http.post(`${API}/people/work-suspensions/${suspension.id}/end`, async ({ request }) => {
        ended = await request.json();
        return HttpResponse.json({ ...suspension, status: 'ENDED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CaseDetailPage caseId={CASE} />);
    expect(await screen.findByText('QĐ-TĐC-01')).toBeInTheDocument();
    expect(screen.getByText('50%')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Suspend work' }));
    let drawer = await screen.findByRole('dialog');
    const from = within(drawer).getByLabelText('From');
    await user.clear(from);
    await pickDate(user, from, '22/12/2026');
    await pickDate(user, within(drawer).getByLabelText('To'), '31/12/2026');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(created).toMatchObject({
        employmentId: EMP,
        caseId: CASE,
        fromDate: '2026-12-22',
        toDate: '2026-12-31',
        specialCase: false,
        reason: 'Late three times',
      }),
    );

    await user.click(screen.getByRole('button', { name: 'End the suspension' }));
    drawer = await screen.findByRole('dialog', { name: 'End the suspension' });
    await user.click(within(drawer).getByRole('combobox', { name: 'Outcome' }));
    await user.click(await screen.findByTitle('Not disciplined (full salary back)'));
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(ended).toMatchObject({ outcome: 'NOT_DISCIPLINED', version: 0 }));
  });

  it('cancels an active suspension with its reason (P2C Dev8, gap 2)', async () => {
    let body: unknown;
    mockCase(kase({ status: 'HEARING' }), [suspension]);
    server.use(
      http.post(`${API}/people/work-suspensions/${suspension.id}/cancel`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...suspension, status: 'CANCELLED', cancelReason: 'Opened by mistake', version: 1 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CaseDetailPage caseId={CASE} />);
    await user.click(await screen.findByRole('button', { name: 'Cancel' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Reason for cancelling'), 'Opened by mistake');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Opened by mistake', version: 0 }));
  });

  it('closes a heard case without a sanction (P2C Dev8, gap 4)', async () => {
    let body: unknown;
    mockCase(kase({ status: 'HEARING', hearingDate: '2026-12-15', version: 2 }));
    server.use(
      http.post(`${API}/people/discipline-cases/${CASE}/close`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(kase({ status: 'CLOSED', closedOn: '2026-12-30', closeReason: 'No violation', version: 3 }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CaseDetailPage caseId={CASE} />);
    await user.click(await screen.findByRole('button', { name: 'Close without a sanction' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Reason for closing'), 'No violation');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ reason: 'No violation', version: 2 }));
  });

  it('uploads the hearing minutes (P2C Dev8, gap 3)', async () => {
    let got: FormData | undefined;
    mockCase(kase({ status: 'HEARING', hearingDate: '2026-12-15', version: 2 }));
    server.use(
      http.post(`${API}/people/discipline-cases/${CASE}/minutes`, async ({ request }) => {
        got = await request.formData();
        return HttpResponse.json(kase({ status: 'HEARING', hearingDate: '2026-12-15', hearingMinutesDocumentId: '018f0000-0000-7000-8000-0000000000d1', version: 3 }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    const { container } = renderPage(<CaseDetailPage caseId={CASE} />);
    expect(await screen.findByText('No minutes yet')).toBeInTheDocument();
    const input = container.querySelector('input[type=file]') as HTMLInputElement;
    await user.upload(input, new File(['%PDF'], 'minutes.pdf', { type: 'application/pdf' }));
    await waitFor(() => expect(got?.get('version')).toBe('2'));
    expect((got?.get('file') as File).name).toBe('minutes.pdf');
  });

  it('closes an open case without a sanction (PPL-P2C-18)', async () => {
    let body: unknown;
    mockCase(kase());
    server.use(
      http.post(`${API}/people/discipline-cases/${CASE}/close`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(kase({ status: 'CLOSED', closedOn: '2026-12-30', closeReason: 'Limitation expired', version: 2 }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CaseDetailPage caseId={CASE} />);
    await user.click(await screen.findByRole('button', { name: 'Close without a sanction' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Reason for closing'), 'Limitation expired');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Limitation expired', version: 1 }));
  });

  it('offers the pre-filled separation after a dismissal unless one exists (PPL-P2C-18)', async () => {
    mockCase(kase({ status: 'CLOSED', sanctionCode: 'DISMISSAL', decisionNo: 'QĐ-KL-07', closedOn: '2026-12-30', version: 4 }));
    server.use(
      http.get(`${API}/people/employments/${EMP}/separation`, () => HttpResponse.json({ status: 404, code: 'not-found' }, { status: 404 })),
      http.get(`${API}/people/separations/reasons`, () => HttpResponse.json({ legalGrounds: [], subReasons: [] })),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CaseDetailPage caseId={CASE} />);
    await user.click(await screen.findByRole('button', { name: 'Open the separation' }));
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByText(/dismissal decision QĐ-KL-07/)).toBeInTheDocument();
  });

  it('hides the separation button when the employment already has one', async () => {
    mockCase(kase({ status: 'CLOSED', sanctionCode: 'DISMISSAL', decisionNo: 'QĐ-KL-07', closedOn: '2026-12-30', version: 4 }));
    server.use(http.get(`${API}/people/employments/${EMP}/separation`, () => HttpResponse.json({ id: 'x', status: 'DRAFT' })));
    await changeLanguage('en');
    renderPage(<CaseDetailPage caseId={CASE} />);
    expect(await screen.findByText(/the dismissal was decided/)).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Open the separation' })).not.toBeInTheDocument());
  });

  it('shows a closed dismissal', async () => {
    mockCase(kase({ status: 'CLOSED', sanctionCode: 'DISMISSAL', closedOn: '2026-12-30', version: 4 }));
    await changeLanguage('en');
    renderPage(<CaseDetailPage caseId={CASE} />);
    expect(await screen.findByText(/the dismissal was decided/)).toBeInTheDocument();
  });
});

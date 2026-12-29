import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { ExitInterviewView, ObligationView, OffboardingOverview, OpenObligation, PostSeparationOverview } from './offboardingApi';
import { OffboardingSection } from './OffboardingSection';
import { PostSeparationListPage, PostSeparationSection } from './PostSeparation';
import { MyExitInterviewPage } from './MyExitInterviewPage';

const EMP = '018f0000-0000-7000-8000-0000000000e1';
const SEP = '018f0000-0000-7000-8000-0000000000f1';
const ASSET = '018f0000-0000-7000-8000-0000000000f3';
const OBL = '018f0000-0000-7000-8000-0000000000f4';
const OBL2 = '018f0000-0000-7000-8000-0000000000f5';

const overview: OffboardingOverview = {
  separationId: SEP,
  employmentId: EMP,
  employeeNo: 'NV0001',
  employeeName: 'Nguyễn Văn An',
  separationStatus: 'SCHEDULED',
  lastWorkingDate: '2026-12-31',
  terminationDate: '2027-01-01',
  accessRevocationDate: '2026-12-31',
  checklist: null,
  clearanceOpen: 0,
  assets: [
    {
      id: ASSET,
      assetCategory: 'IT_EQUIPMENT',
      assetName: 'Laptop Dell',
      assetTag: 'SN-01',
      quantity: 1,
      returnDueDate: '2026-12-31',
      status: 'PENDING',
      version: 2,
    },
  ],
  assetsOutstanding: 1,
  handover: null,
  exitInterview: null,
  ready: false,
};

const lookups = [http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [], total: 0, page: 0, size: 20 }))];

describe('OffboardingSection (BR-PPL-062)', () => {
  it('shows readiness and records an asset return with the version', async () => {
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/people/separations/${SEP}/offboarding`, () => HttpResponse.json(overview)),
      http.put(`${API}/people/separations/${SEP}/offboarding/assets/${ASSET}`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...overview.assets[0], status: 'RETURNED', version: 3 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<OffboardingSection separationId={SEP} />);

    expect(await screen.findByText('Clearance in progress')).toBeInTheDocument();
    expect(screen.getByText('Laptop Dell')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Record return' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Condition / note'), 'Good condition');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toMatchObject({ status: 'RETURNED', conditionNote: 'Good condition', version: 2, assetName: 'Laptop Dell' }),
    );
    expect((body as { returnedOn: string }).returnedOn).toMatch(/^\d{4}-\d{2}-\d{2}$/);
  }, 30_000);

  it('adds an asset, saves the hand-over and invites to the exit interview', async () => {
    let asset: unknown;
    let handover: unknown;
    let invited = false;
    server.use(
      ...lookups,
      http.get(`${API}/people/separations/${SEP}/offboarding`, () => HttpResponse.json({ ...overview, assets: [], assetsOutstanding: 0 })),
      http.post(`${API}/people/separations/${SEP}/offboarding/assets`, async ({ request }) => {
        asset = await request.json();
        return HttpResponse.json(overview.assets[0], { status: 201 });
      }),
      http.put(`${API}/people/separations/${SEP}/offboarding/handover`, async ({ request }) => {
        handover = await request.json();
        return HttpResponse.json({ id: 'h1', status: 'DRAFT', version: 0 });
      }),
      http.post(`${API}/people/separations/${SEP}/offboarding/exit-interview/invite`, () => {
        invited = true;
        return HttpResponse.json(overview);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<OffboardingSection separationId={SEP} />);

    await user.click(await screen.findByRole('button', { name: /Add asset/ }));
    let drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Asset'), 'Thẻ ra vào');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(asset).toMatchObject({ assetCategory: 'IT_EQUIPMENT', assetName: 'Thẻ ra vào', quantity: 1, returnDueDate: '2026-12-31' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    await user.click(screen.getByRole('button', { name: /Record hand-over/ }));
    drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Work handed over'), 'Hồ sơ khách hàng A');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(handover).toMatchObject({ workItems: 'Hồ sơ khách hàng A', version: null, receiverEmploymentId: null }));

    await user.click(screen.getByRole('button', { name: /Invite to survey/ }));
    await waitFor(() => expect(invited).toBe(true));
  }, 30_000);
});

const obligation = (o: Partial<ObligationView>): ObligationView => ({
  id: OBL,
  obligationCode: 'SI_BOOK_RETURN',
  anchor: 'TERMINATION',
  dueDate: '2027-01-15',
  status: 'OPEN',
  overdue: false,
  version: 1,
  ...o,
});

describe('Post-separation obligations (BR-PPL-076)', () => {
  const post: PostSeparationOverview = {
    separationId: SEP,
    employmentId: EMP,
    employeeNo: 'NV0001',
    employeeName: 'Nguyễn Văn An',
    terminationDate: '2027-01-01',
    separationStatus: 'SCHEDULED',
    rehireEligible: true,
    essReadOnlyUntil: '2027-03-01',
    siBookCustody: 'EMPLOYER',
    obligations: [obligation({}), obligation({ id: OBL2, obligationCode: 'WORK_CONFIRMATION', status: 'AWAITING_REQUEST', dueDate: null, version: 4 })],
  };

  it('lists obligations, records a request, waives one and clears the rehire flag', async () => {
    let request: unknown;
    let waived: unknown;
    let rehire: unknown;
    server.use(
      http.get(`${API}/people/separations/${SEP}/post-separation`, () => HttpResponse.json(post)),
      http.post(`${API}/people/post-separation/obligations/${OBL2}/request`, async ({ request: r }) => {
        request = await r.json();
        return HttpResponse.json(post.obligations[1]);
      }),
      http.post(`${API}/people/post-separation/obligations/${OBL}/waive`, async ({ request: r }) => {
        waived = await r.json();
        return HttpResponse.json(post.obligations[0]);
      }),
      http.post(`${API}/people/separations/${SEP}/post-separation/rehire-eligibility`, async ({ request: r }) => {
        rehire = await r.json();
        return HttpResponse.json({ ...post, rehireEligible: false });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PostSeparationSection separationId={SEP} />);

    expect(await screen.findByText('Close and return the SI book')).toBeInTheDocument();
    expect(screen.getByText('Awaiting request')).toBeInTheDocument();
    expect(screen.getByText('Held by the employer')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Record request' }));
    let drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(request).toMatchObject({ version: 4 }));
    expect((request as { requestedOn: string }).requestedOn).toMatch(/^\d{4}-\d{2}-\d{2}$/);
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    await user.click(screen.getAllByRole('button', { name: 'Waive' })[0]!);
    drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText(/Reason/), 'Không áp dụng');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(waived).toEqual({ note: 'Không áp dụng', version: 1 }));

    await user.click(screen.getByRole('switch', { name: 'Eligible for rehire' }));
    await waitFor(() => expect(rehire).toEqual({ eligible: false }));
  }, 30_000);

  it('completes an obligation from the work list with an uploaded document', async () => {
    let uploaded = false;
    let completed: unknown;
    const rows: OpenObligation[] = [
      { separationId: SEP, employmentId: EMP, employeeNo: 'NV0001', employeeName: 'Nguyễn Văn An', terminationDate: '2027-01-01', obligation: obligation({ overdue: true }) },
    ];
    let overdueParam: string | null = null;
    server.use(
      http.get(`${API}/people/post-separation/obligations`, ({ request }) => {
        overdueParam = new URL(request.url).searchParams.get('overdueOnly');
        return HttpResponse.json(rows);
      }),
      http.post(`${API}/people/post-separation/obligations/${OBL}/documents`, () => {
        uploaded = true;
        return HttpResponse.json({ id: 'doc-1' }, { status: 201 });
      }),
      http.post(`${API}/people/post-separation/obligations/${OBL}/complete`, async ({ request }) => {
        completed = await request.json();
        return HttpResponse.json(obligation({ status: 'DONE' }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    const { container } = renderPage(<PostSeparationListPage />);

    expect(await screen.findByText('NV0001 · Nguyễn Văn An')).toBeInTheDocument();
    expect(screen.getByText('Overdue')).toBeInTheDocument();
    await user.click(screen.getByRole('checkbox', { name: 'Overdue only' }));
    await waitFor(() => expect(overdueParam).toBe('true'));

    await user.click(screen.getByRole('button', { name: 'Complete' }));
    const drawer = await screen.findByRole('dialog');
    const input = drawer.querySelector('input[type="file"]') as HTMLInputElement;
    await user.upload(input, new File(['scan'], 'so-bhxh.pdf', { type: 'application/pdf' }));
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(completed).toMatchObject({ documentId: 'doc-1', version: 1, note: null }));
    expect(uploaded).toBe(true);
    expect(container).toBeTruthy();
  }, 30_000);
});

describe('MyExitInterviewPage (BR-PPL-062 ESS)', () => {
  const invited: ExitInterviewView = { id: 'x1', status: 'INVITED', answers: {}, answersHidden: false, version: 0 };

  it('says so when there is no invitation', async () => {
    server.use(http.get(`${API}/people/me/exit-interview`, () => new HttpResponse(null, { status: 204 })));
    await changeLanguage('en');
    renderPage(<MyExitInterviewPage />);
    expect(await screen.findByText('You have no exit survey invitation.')).toBeInTheDocument();
  });

  it('submits the survey with the reason, the score and the answers', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/people/me/exit-interview`, () => HttpResponse.json(invited)),
      http.post(`${API}/people/me/exit-interview`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...invited, status: 'COMPLETED', channel: 'ESS', reasonCategory: 'CAREER', satisfactionScore: 4 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyExitInterviewPage />);

    await user.click(await screen.findByRole('combobox', { name: 'Main reason for leaving' }));
    await user.click(await screen.findByTitle('Career growth'));
    await user.click(screen.getByRole('radio', { name: 'Yes' }));
    await user.type(screen.getByLabelText('What you liked most'), 'Đồng nghiệp');
    await user.click(screen.getByRole('button', { name: 'Send survey' }));
    await waitFor(() =>
      expect(body).toEqual({ declined: false, reasonCategory: 'CAREER', wouldRejoin: true, satisfactionScore: null, answers: { WHAT_WENT_WELL: 'Đồng nghiệp' } }),
    );
    expect(await screen.findByText('You have completed the survey. Thank you!')).toBeInTheDocument();
  }, 30_000);

  it('declines the survey', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/people/me/exit-interview`, () => HttpResponse.json(invited)),
      http.post(`${API}/people/me/exit-interview`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...invited, status: 'DECLINED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyExitInterviewPage />);
    await user.click(await screen.findByRole('button', { name: 'Decline' }));
    await waitFor(() => expect(body).toEqual({ declined: true }));
  });
});

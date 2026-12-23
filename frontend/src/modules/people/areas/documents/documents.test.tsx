import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { meFixture } from '@/test/fixtures';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { EmployeeProfile } from '../../common';
import type { CategoryView, EmployeeDocumentView, EnvelopeView, LetterView } from './api';
import { EmployeeDocumentsTab } from './EmployeeDocumentsTab';
import { LettersPage, MyLettersPage } from './LettersPages';
import { DocumentCategoriesPage, RetentionPage } from './AdminPages';

const EMP = '018f0000-0000-7000-8000-0000000000e1';
const PERSON = '018f0000-0000-7000-8000-0000000000e2';
const PP = `${API}/people`;

const profile: EmployeeProfile = {
  employment: { employmentId: EMP, employeeNo: 'NV0001', status: 'ACTIVE' },
  person: { id: PERSON, fullName: 'Nguyễn Văn A', ethnicityRecorded: false, religionRecorded: false, anonymised: false, version: 1 },
  otherEmployments: [],
  primaryAssignment: null,
  tabs: {},
  asOf: '2026-12-01',
};

const categories: CategoryView[] = [
  {
    id: 'c1',
    code: 'LABOUR_CONTRACT',
    nameVi: 'Hợp đồng lao động',
    nameEn: 'Labour contracts',
    retentionYears: 5,
    effectiveRetentionYears: 10,
    retentionAnchor: 'EMPLOYMENT_END',
    statutory: true,
    confidentiality: 'CONFIDENTIAL',
    essVisible: true,
    active: true,
    version: 0,
  },
  {
    id: 'c2',
    code: 'HEALTH',
    nameVi: 'Hồ sơ sức khỏe',
    nameEn: 'Health records',
    retentionYears: 5,
    effectiveRetentionYears: 5,
    retentionAnchor: 'EMPLOYMENT_END',
    statutory: false,
    confidentiality: 'RESTRICTED',
    essVisible: false,
    active: true,
    version: 3,
  },
];

const doc: EmployeeDocumentView = {
  id: 'd1',
  personId: PERSON,
  categoryCode: 'LABOUR_CONTRACT',
  documentId: 'core-1',
  title: 'HĐLĐ 2026',
  confidentiality: 'CONFIDENTIAL',
  versionNo: 1,
  status: 'ACTIVE',
  retentionUntil: null,
  held: true,
  createdAt: '2026-11-01T02:00:00Z',
  version: 4,
};

const envelope: EnvelopeView = {
  id: 'env1',
  subjectType: 'CONTRACT',
  subjectId: 'k1',
  personId: PERSON,
  documentId: 'core-1',
  providerCode: 'FAKE',
  status: 'SENT',
  signers: [
    { role: 'EMPLOYEE', name: 'Nguyễn Văn A', status: 'PENDING' },
    { role: 'EMPLOYER', name: 'Trần B', status: 'PENDING' },
  ],
  nationalPlatformStatus: 'NONE',
  expiresOn: '2026-12-20',
  version: 0,
};

const letter: LetterView = {
  id: 'l1',
  personId: PERSON,
  employmentId: EMP,
  employeeNo: 'NV0001',
  fullName: 'Nguyễn Văn A',
  letterType: 'INCOME_CONFIRMATION',
  language: 'VI',
  channel: 'HR',
  status: 'FAILED',
  failureReason: 'income-source-unavailable',
  createdAt: '2026-12-01T02:00:00Z',
  version: 1,
};

const base = [http.get(`${API}/core/me`, () => HttpResponse.json(meFixture)), http.get(`${PP}/document-categories`, () => HttpResponse.json(categories))];

describe('EmployeeDocumentsTab', () => {
  it('lists documents with hold flag, withdraws with the version and places a legal hold', async () => {
    let withdrawBody: unknown;
    let holdBody: unknown;
    server.use(
      ...base,
      http.get(`${PP}/persons/${PERSON}/documents`, () => HttpResponse.json([doc])),
      http.get(`${PP}/persons/${PERSON}/legal-holds`, () => HttpResponse.json([])),
      http.get(`${PP}/persons/${PERSON}/esign/envelopes`, () => HttpResponse.json([envelope])),
      http.post(`${PP}/employee-documents/d1/withdraw`, async ({ request }) => {
        withdrawBody = await request.json();
        return HttpResponse.json({ ...doc, status: 'WITHDRAWN' });
      }),
      http.post(`${PP}/persons/${PERSON}/legal-holds`, async ({ request }) => {
        holdBody = await request.json();
        return HttpResponse.json({ id: 'h1', personId: PERSON, reason: 'x', status: 'ACTIVE', placedAt: '2026-12-01T00:00:00Z', version: 0 }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<EmployeeDocumentsTab employmentId={EMP} personId={PERSON} profile={profile} />);

    expect(await screen.findByText('HĐLĐ 2026')).toBeInTheDocument();
    expect(await screen.findByText('Labour contracts')).toBeInTheDocument();
    expect(screen.getAllByText('Legal hold').length).toBeGreaterThan(0);
    expect(screen.getByText('Kept (legal period not set)')).toBeInTheDocument();
    // e-signature envelope of the person
    expect(await screen.findByText('Waiting for signatures')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Withdraw' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(withdrawBody).toEqual({ version: 4 }));

    await user.click(screen.getByRole('button', { name: /Place legal hold/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Reason'), 'Labour dispute 2026');
    await user.type(within(drawer).getByLabelText('Case reference'), 'TA-01');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(holdBody).toEqual({ categoryCode: null, reason: 'Labour dispute 2026', caseRef: 'TA-01' }));
  });
});

describe('DocumentCategoriesPage', () => {
  it('shows effective retention and edits a category with its version', async () => {
    let body: unknown;
    server.use(
      ...base,
      http.put(`${PP}/document-categories/HEALTH`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(categories[1]);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<DocumentCategoriesPage />);

    expect(await screen.findByText('Hồ sơ sức khỏe')).toBeInTheDocument();
    expect(screen.getByText('10')).toBeInTheDocument();
    expect(screen.getByText('Restricted')).toBeInTheDocument();

    await user.click(screen.getAllByRole('button', { name: 'Edit' })[1]!);
    const drawer = await screen.findByRole('dialog');
    const years = within(drawer).getByLabelText('Retention (years)');
    await user.clear(years);
    await user.type(years, '7');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toMatchObject({ nameVi: 'Hồ sơ sức khỏe', retentionYears: 7, confidentiality: 'RESTRICTED', version: 3 }));
  });
});

describe('RetentionPage', () => {
  it('lists due documents and verifies the deletion log', async () => {
    server.use(
      ...base,
      http.get(`${PP}/retention/documents/due`, () =>
        HttpResponse.json([{ hrDocumentId: 'd9', personId: PERSON, categoryCode: 'HEALTH', retentionUntil: '2026-01-01', held: false }]),
      ),
      http.get(`${PP}/retention/persons/due`, () => HttpResponse.json([])),
      http.get(`${PP}/retention/purge-log`, () => HttpResponse.json([])),
      http.get(`${PP}/retention/purge-log/verify`, () => HttpResponse.json({ entries: 3, valid: false, firstBrokenSeq: 2 })),
      http.get(`${PP}/persons/${PERSON}`, () => HttpResponse.json({ id: PERSON, fullName: 'Nguyễn Văn A' })),
      http.get(`${PP}/persons/${PERSON}/employments`, () => HttpResponse.json([])),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RetentionPage />);

    expect(await screen.findByText('Health records')).toBeInTheDocument();
    expect(screen.getByText('01/01/2026')).toBeInTheDocument();

    await user.click(screen.getByRole('tab', { name: 'Deletion log' }));
    await user.click(await screen.findByRole('button', { name: 'Verify log' }));
    await waitFor(() => expect(document.body.textContent).toContain('Log broken at entry 2'));
  });
});

describe('Letters', () => {
  it('HR sees the failure reason and retries a failed letter', async () => {
    let retried = false;
    server.use(
      ...base,
      http.get(`${PP}/letters`, () => HttpResponse.json([letter])),
      http.post(`${PP}/letters/l1/retry`, () => {
        retried = true;
        return HttpResponse.json({ ...letter, status: 'ISSUED', failureReason: null });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<LettersPage />);

    expect(await screen.findByText('Income confirmation')).toBeInTheDocument();
    expect(screen.getByText('Generation failed')).toBeInTheDocument();
    expect(screen.getByText(/Income confirmations need the payroll connection/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    await waitFor(() => expect(retried).toBe(true));
  });

  it('employee requests a letter in English', async () => {
    let body: unknown;
    server.use(
      ...base,
      http.get(`${PP}/me/letters`, () => HttpResponse.json([])),
      http.get(`${PP}/me/profile`, () => HttpResponse.json({ personId: PERSON, fullName: 'A', employments: [], identityDocuments: [], addresses: [], contacts: [], qualifications: [], taxResidency: [] })),
      http.post(`${PP}/me/letters`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...letter, channel: 'ESS', status: 'PENDING_APPROVAL' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyLettersPage />);

    await user.click(await screen.findByRole('button', { name: /Request a letter/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText('Letter'));
    await user.click(await screen.findByTitle('Visa support letter'));
    await user.click(within(drawer).getByLabelText('Language'));
    await user.click(await screen.findByTitle('English'));
    await user.type(within(drawer).getByLabelText('Purpose'), 'Schengen visa');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toEqual({ employmentId: null, letterType: 'VISA_SUPPORT', language: 'EN', purpose: 'Schengen visa', addressee: null, incomeMonths: null }),
    );
  });
});

import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { meFixture } from '@/test/fixtures';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { EmployeeProfile } from '../../common';
import type { CertificateView, ChangeRequestView, EmergencyContactView } from './api';
import { EmergencyContactsTab } from './EmergencyContactsTab';
import { CertificatesTab } from './CertificatesTab';
import { ChangeRequestsPage, MyChangeRequestsPage } from './ChangeRequestsPages';

const EMP = '018f0000-0000-7000-8000-0000000000e1';
const PERSON = '018f0000-0000-7000-8000-0000000000e2';
const P = `${API}/people/persons/${PERSON}`;

const profile: EmployeeProfile = {
  employment: { employmentId: EMP, employeeNo: 'NV0001', status: 'ACTIVE' },
  person: { id: PERSON, fullName: 'Nguyễn Văn A', ethnicityRecorded: false, religionRecorded: false, anonymised: false, version: 1 },
  otherEmployments: [],
  primaryAssignment: null,
  tabs: {},
  asOf: '2026-12-01',
};
const props = { employmentId: EMP, personId: PERSON, profile };

const contact: EmergencyContactView = {
  id: 'ec1',
  personId: PERSON,
  fullName: 'Trần Thị B',
  relationshipCode: 'SPOUSE',
  phone: '0901234567',
  priority: 1,
  version: 2,
};

const lookups = [http.get(`${API}/core/me`, () => HttpResponse.json(meFixture)), http.get(`${API}/core/*`, () => HttpResponse.json([]))];

describe('EmergencyContactsTab', () => {
  it('lists contacts, adds one and converts a legacy note', async () => {
    const posted: unknown[] = [];
    server.use(
      ...lookups,
      http.get(`${P}/emergency-contacts`, () => HttpResponse.json([contact])),
      http.get(`${P}/emergency-contacts/legacy-notes`, () => HttpResponse.json([{ contactId: 'pc1', text: 'Mẹ - 0912000111' }])),
      http.post(`${P}/emergency-contacts`, async ({ request }) => {
        posted.push(await request.json());
        return HttpResponse.json({ ...contact, id: 'ec2' }, { status: 201 });
      }),
      http.post(`${P}/emergency-contacts/convert-legacy`, async ({ request }) => {
        posted.push(await request.json());
        return HttpResponse.json({ ...contact, id: 'ec3' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<EmergencyContactsTab {...props} />);

    expect(await screen.findByText('Trần Thị B')).toBeInTheDocument();
    expect(await screen.findByText('Mẹ - 0912000111')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Add contact/ }));
    let drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Full name'), 'Lê Văn C');
    await user.type(within(drawer).getByLabelText('Phone'), '0987654321');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(posted[0]).toMatchObject({ fullName: 'Lê Văn C', phone: '0987654321', email: null }));

    await user.click(screen.getByRole('button', { name: 'Convert' }));
    drawer = (await screen.findAllByRole('dialog')).at(-1)!;
    const phone = within(drawer).getByLabelText('Phone');
    await user.type(phone, '0912000111');
    await user.click(within(drawer).getByRole('button', { name: /Save/ }));
    await waitFor(() => expect(posted[1]).toMatchObject({ contactId: 'pc1', contact: { fullName: 'Mẹ - 0912000111', phone: '0912000111' } }));
  });
});

describe('CertificatesTab', () => {
  it('shows the OSH requirement and revokes a certificate with its version', async () => {
    const cert: CertificateView = {
      id: 'ce1',
      personId: PERSON,
      certificateTypeCode: 'OSH',
      name: 'Huấn luyện ATVSLĐ nhóm 3',
      expiryDate: '2026-12-31',
      safetyTraining: true,
      status: 'ACTIVE',
      version: 5,
    };
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${P}/certificates`, () => HttpResponse.json([cert])),
      http.get(`${P}/safety-training`, () =>
        HttpResponse.json({ personId: PERSON, required: true, valid: false, validUntil: null, reasons: ['HAZARDOUS_JOB_TITLE'] }),
      ),
      http.get(`${P}/identity-verifications`, () =>
        HttpResponse.json([
          {
            id: 'v1',
            personId: PERSON,
            method: 'VNEID_QR',
            assuranceLevel: 1,
            outcome: 'MISMATCH',
            matchedFields: ['nationalId'],
            mismatchedFields: ['fullName'],
            verifiedAt: '2026-11-01T03:00:00Z',
          },
        ]),
      ),
      http.get(`${API}/people/identity-verification/capabilities`, () => HttpResponse.json({ vneidAvailable: false, methods: ['VNEID_QR'] })),
      http.post(`${P}/certificates/ce1/revoke`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...cert, status: 'REVOKED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CertificatesTab {...props} />);

    expect(await screen.findByText('Huấn luyện ATVSLĐ nhóm 3')).toBeInTheDocument();
    expect(await screen.findByText(/No valid occupational safety training certificate/)).toBeInTheDocument();
    expect(screen.getByText('hazardous job title')).toBeInTheDocument();
    expect(await screen.findByText('Mismatch')).toBeInTheDocument();
    expect(screen.getByText('fullName')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Verify with VNeID' })).toBeDisabled();

    await user.click(screen.getByRole('button', { name: 'Revoke' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ version: 5 }));
  });
});

describe('Change requests', () => {
  const request: ChangeRequestView = {
    id: 'r1',
    personId: PERSON,
    employeeNo: 'NV0001',
    fullName: 'Nguyễn Văn A',
    requestType: 'ADDRESS',
    channel: 'ESS',
    changedFields: ['addressLine'],
    values: { addressType: 'CURRENT', addressLine: '12 Lý Thường Kiệt' },
    effectiveDate: '2026-12-15',
    directUpdate: false,
    status: 'PENDING_APPROVAL',
    createdAt: '2026-12-01T02:00:00Z',
    version: 0,
  };

  it('HR sees pending requests with the proposed values', async () => {
    server.use(...lookups, http.get(`${API}/people/personal-change-requests`, () => HttpResponse.json([request])));
    await changeLanguage('en');
    renderPage(<ChangeRequestsPage />);
    expect(await screen.findByText('NV0001 – Nguyễn Văn A')).toBeInTheDocument();
    expect(screen.getByText('Street address: 12 Lý Thường Kiệt')).toBeInTheDocument();
    expect(screen.getAllByText('Waiting for approval').length).toBeGreaterThan(0);
  });

  it('employee submits a phone change that applies directly', async () => {
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/people/me/change-requests`, () => HttpResponse.json([])),
      http.get(`${API}/people/me/emergency-contacts`, () => HttpResponse.json([contact])),
      http.post(`${API}/people/me/change-requests`, async ({ request: r }) => {
        body = await r.json();
        return HttpResponse.json({ ...request, requestType: 'CONTACT', status: 'APPLIED', directUpdate: true }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyChangeRequestsPage />);

    expect(await screen.findByText('Trần Thị B')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Request a change/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText('What to change'));
    await user.click(await screen.findByTitle('Phone / e-mail'));
    await user.click(within(drawer).getByLabelText('Contact type'));
    await user.click(await screen.findByTitle('Mobile'));
    await user.type(within(drawer).getByLabelText('Value'), '0911222333');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toEqual({
        requestType: 'CONTACT',
        effectiveDate: null,
        values: { contactType: 'MOBILE', value: '0911222333' },
        note: null,
        evidenceDocumentId: null,
      }),
    );
  });
});

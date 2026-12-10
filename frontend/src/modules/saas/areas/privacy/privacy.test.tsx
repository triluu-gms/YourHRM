import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { SaasPermissions as P } from '../../permissions';
import type { DsrView, Inventory, Notice, Purpose } from './api';
import { InventoryPage } from './InventoryPage';
import { RetentionRegisterPage } from './RetentionRegisterPage';
import { ConsentPage } from './ConsentPage';
import { DsrInboxPage } from './DsrInboxPage';
import { DsrDetailPage } from './DsrDetailPage';
import { DpiaPage } from './DpiaPage';
import { IncidentsPage } from './IncidentsPage';
import { meSaas } from './testing';

const PRIV = `${API}/saas/privacy`;
const PERSON = '018f0000-0000-7000-8000-00000000a001';
const DSR = '018f0000-0000-7000-8000-00000000d001';

beforeEach(async () => {
  await changeLanguage('en');
  URL.createObjectURL = () => 'blob:x';
  URL.revokeObjectURL = () => {};
  server.use(
    http.get(`${API}/core/me`, () => HttpResponse.json(meSaas())),
    http.get(`${API}/people/persons/${PERSON}`, () => HttpResponse.json({ id: PERSON, fullName: 'Nguyễn Văn A' })),
  );
});

const inventory: Inventory = {
  hostingLocation: 'VN',
  processors: [{ name: 'YourHRM (vendor)', role: 'PROCESSOR', service: 'HRM SaaS', location: 'VN' }],
  entries: [
    {
      module: 'hr',
      code: 'hr.identity',
      nameVi: 'Giấy tờ tùy thân',
      nameEn: 'Identity documents',
      classification: 'SENSITIVE',
      piiClass: 'P3',
      lawfulBasis: 'LEGAL_OBLIGATION',
      purposeVi: 'Quản lý lao động',
      purposeEn: 'Labour administration',
      fields: ['hr.person.national_id'],
      retentionCategory: 'HR_LABOUR_RECORD',
      retention: { retentionPeriod: 'P10Y', legalFloor: 'P5Y', anchorEvent: 'EMPLOYMENT_END', action: 'ANONYMISE', platformDefault: true },
      consentPurpose: null,
    },
  ],
  consentPurposes: [],
  registeredModules: ['hr'],
  missingModules: ['core', 'pay'],
  categoriesWithoutRetention: [],
};

describe('InventoryPage', () => {
  it('lists the categories, flags the missing modules and exports to Excel', async () => {
    let exported = false;
    server.use(
      http.get(`${PRIV}/inventory`, () => HttpResponse.json(inventory)),
      http.get(`${PRIV}/inventory/export`, () => {
        exported = true;
        return new HttpResponse(new Blob(['x']), { headers: { 'Content-Type': 'application/octet-stream', 'Content-Disposition': 'attachment; filename="inv.xlsx"' } });
      }),
    );
    const user = userEvent.setup();
    renderPage(<InventoryPage />);
    expect(await screen.findByText('Identity documents')).toBeInTheDocument();
    expect(screen.getByText('2 modules have not registered their personal data yet')).toBeInTheDocument();
    expect(screen.getByText('Payroll')).toBeInTheDocument();
    expect(screen.getByText('10 years')).toBeInTheDocument();
    expect(screen.getByText('Sensitive')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Export to Excel/ }));
    await waitFor(() => expect(exported).toBe(true));
  });
});

describe('RetentionRegisterPage', () => {
  it('shows the read-only register', async () => {
    server.use(
      http.get(`${PRIV}/retention-policies`, () =>
        HttpResponse.json([{ dataCategory: 'PAYROLL_RESULT', retentionPeriod: 'P10Y', legalFloor: 'P10Y', anchorEvent: 'RECORD_DATE', action: 'ARCHIVE', global: true }]),
      ),
    );
    renderPage(<RetentionRegisterPage />);
    expect(await screen.findByText('Payroll results')).toBeInTheDocument();
    expect(screen.getAllByText('10 years')).toHaveLength(2);
    expect(screen.getByText('Platform default')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Edit/ })).not.toBeInTheDocument();
  });
});

const purpose: Purpose = { code: 'tenant.photo', module: 'tenant', subjectType: 'PERSON', nameVi: 'Ảnh nội bộ', nameEn: 'Internal photos', active: true, currentNoticeVersion: null };
const draft: Notice = {
  id: 'n1',
  purposeCode: 'tenant.photo',
  versionNo: 1,
  titleVi: 'Thông báo ảnh',
  titleEn: 'Photo notice',
  bodyVi: 'Nội dung',
  bodyEn: 'Body',
  validFrom: '2027-01-01',
  requiresReconsent: false,
  status: 'DRAFT',
  publishedAt: null,
  version: 3,
};

describe('ConsentPage', () => {
  it('opens the notices of a purpose and publishes a draft with its version', async () => {
    let body: unknown;
    server.use(
      http.get(`${PRIV}/consent-purposes`, () => HttpResponse.json([purpose])),
      http.get(`${PRIV}/consent-notices`, () => HttpResponse.json([draft])),
      http.post(`${PRIV}/consent-notices/n1/publish`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...draft, status: 'PUBLISHED', publishedAt: '2026-12-09T03:00:00Z', version: 4 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<ConsentPage />);
    expect(await screen.findByText('Internal photos')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /New purpose/ })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Notices' }));
    expect(await screen.findByText('Photo notice')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Publish' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ version: 3 }));
  });

  it('opens on the person HR came from and records a paper consent for a People purpose', async () => {
    let body: unknown;
    const religion = {
      purposeCode: 'hr.religion',
      nameVi: 'Ghi nhận tôn giáo',
      nameEn: 'Recording religion',
      notice: { ...draft, purposeCode: 'hr.religion', status: 'PUBLISHED', versionNo: 1 },
      consented: false,
      reconsentRequired: false,
      current: null,
    };
    server.use(
      http.get(`${PRIV}/consent-purposes`, () => HttpResponse.json([purpose])),
      http.get(`${PRIV}/consents/subjects/PERSON/${PERSON}`, () => HttpResponse.json([religion])),
      http.get(`${PRIV}/consents/subjects/PERSON/${PERSON}/history`, () => HttpResponse.json([])),
      http.post(`${PRIV}/consents`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({});
      }),
    );
    const user = userEvent.setup();
    renderPage(<ConsentPage initialPersonId={PERSON} />);
    expect(await screen.findByText('Recording religion')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Record consent' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() =>
      expect(body).toEqual({ subjectType: 'PERSON', subjectId: PERSON, purposeCode: 'hr.religion', noticeVersion: 1, channel: 'PAPER' }),
    );
  });

  it('hides purpose and notice changes without the permission', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meSaas(P.PRIVACY_VIEW))),
      http.get(`${PRIV}/consent-purposes`, () => HttpResponse.json([purpose])),
      http.get(`${PRIV}/consent-notices`, () => HttpResponse.json([draft])),
    );
    const user = userEvent.setup();
    renderPage(<ConsentPage />);
    expect(await screen.findByText('Internal photos')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New purpose/ })).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Notices' }));
    expect(await screen.findByText('Photo notice')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Publish' })).not.toBeInTheDocument();
  });
});

const dsr = (extra: Partial<DsrView['request']> = {}, flags: Partial<DsrView> = {}): DsrView => ({
  request: {
    id: DSR,
    subjectType: 'PERSON',
    subjectId: PERSON,
    requestType: 'ACCESS',
    channel: 'EMAIL',
    receivedAt: '2026-11-01T02:00:00Z',
    dueAt: '2026-12-01T02:00:00Z',
    deadlineDays: 30,
    status: 'RECEIVED',
    fanoutStatus: {},
    evidence: [],
    version: 1,
    ...extra,
  },
  overdue: true,
  dueSoon: false,
  handlersFinished: false,
  legalHolds: [],
  ...flags,
});

describe('DsrInboxPage', () => {
  it('lists requests with the overdue and due-soon flags', async () => {
    server.use(
      http.get(`${PRIV}/dsr`, () =>
        HttpResponse.json([dsr(), dsr({ id: 'd2', requestType: 'ERASE', status: 'APPROVED' }, { overdue: false, dueSoon: true })]),
      ),
    );
    renderPage(<DsrInboxPage />);
    expect(await screen.findByText('Overdue')).toBeInTheDocument();
    expect(screen.getByText('Due soon')).toBeInTheDocument();
    expect(screen.getByText('Erasure')).toBeInTheDocument();
    expect(await screen.findAllByText('Nguyễn Văn A')).toHaveLength(2);
    expect(screen.getByRole('button', { name: /Register a request/ })).toBeInTheDocument();
  });

  it('hides the intake without DSR permission', async () => {
    server.use(http.get(`${API}/core/me`, () => HttpResponse.json(meSaas(P.PRIVACY_VIEW))), http.get(`${PRIV}/dsr`, () => HttpResponse.json([])));
    renderPage(<DsrInboxPage />);
    expect(await screen.findByText('Data subject requests')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Register a request/ })).not.toBeInTheDocument();
  });
});

describe('DsrDetailPage', () => {
  it('verifies the identity of a received request', async () => {
    let body: unknown;
    server.use(
      http.get(`${PRIV}/dsr/${DSR}`, () => HttpResponse.json(dsr())),
      http.post(`${PRIV}/dsr/${DSR}/verify`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(dsr({ status: 'VERIFYING', verificationMethod: 'ID_DOCUMENT' }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<DsrDetailPage requestId={DSR} />);
    expect(await screen.findByText(/past its due date/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Verify identity' }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('combobox'));
    await user.click(await screen.findByText('Identity document checked'));
    await user.click(within(modal).getByRole('button', { name: 'Verify identity' }));
    await waitFor(() => expect(body).toEqual({ method: 'ID_DOCUMENT' }));
    expect(await screen.findByRole('button', { name: 'Approve' })).toBeInTheDocument();
  });

  it('shows the fan-out, the failed modules and legal holds, and blocks completion until every module answered', async () => {
    server.use(
      http.get(`${PRIV}/dsr/${DSR}`, () =>
        HttpResponse.json(
          dsr(
            { status: 'APPROVED', requestType: 'ERASE', fanoutStatus: { hr: { status: 'RETAINED_LEGAL', reason: 'labour book', retainedUntil: '2036-01-01' }, pay: { status: 'FAILED', error: 'timeout', attempts: 2 } } },
            { overdue: false, legalHolds: ['hr: RETAINED_LEGAL labour book (until 2036-01-01)'] },
          ),
        ),
      ),
    );
    let retried = false;
    server.use(
      http.post(`${PRIV}/dsr/${DSR}/retry`, () => {
        retried = true;
        return HttpResponse.json(dsr({ status: 'APPROVED', requestType: 'ERASE', fanoutStatus: { pay: { status: 'PENDING' } } }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<DsrDetailPage requestId={DSR} />);
    expect(await screen.findByText('Failed modules: Payroll')).toBeInTheDocument();
    expect(screen.getByText('timeout')).toBeInTheDocument();
    expect(screen.getByText('hr: RETAINED_LEGAL labour book (until 2036-01-01)')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Complete' })).toBeDisabled();
    await user.click(screen.getByRole('button', { name: /Retry failed modules/ }));
    await waitFor(() => expect(retried).toBe(true));
  });

  it('downloads the export archive through the signed link and hides it without DSR permission', async () => {
    const opened: string[] = [];
    window.open = ((url: string) => {
      opened.push(url);
      return null;
    }) as typeof window.open;
    server.use(
      http.get(`${PRIV}/dsr/${DSR}`, () => HttpResponse.json(dsr({ status: 'APPROVED', exportObjectKey: 'k', exportSha256: 'abc123', fanoutStatus: { hr: { status: 'DONE' } } }, { overdue: false, handlersFinished: true }))),
      http.get(`${PRIV}/dsr/${DSR}/export`, () => HttpResponse.json({ url: 'https://s3.example/dsr.zip', objectKey: 'k', sha256: 'abc123' })),
    );
    const user = userEvent.setup();
    const { unmount } = renderPage(<DsrDetailPage requestId={DSR} />);
    await user.click(await screen.findByRole('button', { name: /Download the archive/ }));
    await waitFor(() => expect(opened).toEqual(['https://s3.example/dsr.zip']));
    expect(screen.getByRole('button', { name: 'Complete' })).toBeEnabled();
    unmount();

    server.use(http.get(`${API}/core/me`, () => HttpResponse.json(meSaas(P.PRIVACY_VIEW))));
    renderPage(<DsrDetailPage requestId={DSR} />);
    expect(await screen.findByText('You may not download the archive.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Complete' })).not.toBeInTheDocument();
  });
});

describe('DpiaPage', () => {
  it('shows the pre-filled sections and the prompts to complete', async () => {
    server.use(
      http.get(`${PRIV}/dpia`, () =>
        HttpResponse.json({
          tenantName: 'Demo Company',
          generatedAt: '2026-12-09T02:00:00Z',
          hostingLocation: 'VN',
          vendorDpiaReference: 'DPIA-2026',
          sections: [
            { code: 'PROCESSORS', titleVi: 'Bên xử lý', titleEn: 'Processors', lines: ['YourHRM (vendor), VN'], toComplete: false },
            { code: 'RISKS', titleVi: 'Rủi ro', titleEn: 'Risks', lines: [], toComplete: true },
          ],
          inventory,
        }),
      ),
    );
    renderPage(<DpiaPage />);
    expect(await screen.findByText('Processors')).toBeInTheDocument();
    expect(screen.getByText('YourHRM (vendor), VN')).toBeInTheDocument();
    expect(screen.getByText('For the DPO to complete')).toBeInTheDocument();
    expect(screen.getByText('Demo Company')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Download printable/ })).toBeInTheDocument();
  });
});

describe('IncidentsPage', () => {
  it('lists the notified incidents and opens the notice text', async () => {
    server.use(
      http.get(`${PRIV}/incidents`, () =>
        HttpResponse.json([
          {
            incidentId: 'i1',
            summary: { title: 'Leaked backup', severity: 'HIGH', status: 'CONTAINED', dataCategories: ['hr.identity'], detectedAt: '2026-12-01T01:00:00Z' },
            noticeDueAt: '2026-12-02T01:00:00Z',
            notifiedAt: '2026-12-01T10:00:00Z',
            noticeChannel: 'EMAIL',
            noticeText: 'Dear customer, ...',
          },
        ]),
      ),
    );
    const user = userEvent.setup();
    renderPage(<IncidentsPage />);
    expect(await screen.findByText('Leaked backup')).toBeInTheDocument();
    expect(screen.getByText('High')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'View' }));
    expect(await screen.findByText('Dear customer, ...')).toBeInTheDocument();
  });
});

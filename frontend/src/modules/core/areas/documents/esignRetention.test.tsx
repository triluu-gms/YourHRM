import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meFixture } from '@/test/fixtures';
import type { Me } from '@/shared/auth';
import { changeLanguage } from '@/shared/i18n';
import { CorePermissions as P } from '../../permissions';
import type { DocumentView, DueDocument, EsignRequest, RetentionClassPolicy } from './api';
import { DocumentsPanel } from './DocumentsPanel';
import { DocumentRetentionPage } from './DocumentRetentionPage';

const CONTRACT_ID = '018f0000-0000-7000-8000-0000000009a1';
const DOC_ID = '018f0000-0000-7000-8000-0000000009b1';
const REQ_ID = '018f0000-0000-7000-8000-0000000009c1';

const tenantWide = (code: string) => ({
  code,
  scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }],
});
const meWithExtra = (...codes: string[]): Me => ({
  ...meFixture,
  permissions: [...meFixture.permissions, ...codes.map(tenantWide)],
});

const doc: DocumentView = {
  id: DOC_ID,
  documentTypeCode: 'HR_LABOUR_CONTRACT',
  ownerModule: 'hr',
  ownerEntityType: 'hr.contract',
  ownerEntityId: CONTRACT_ID,
  legalEntityId: null,
  title: 'HĐLĐ 007/2026',
  confidentiality: 'CONFIDENTIAL',
  retentionClass: 'EMPLOYEE_FILE',
  status: 'ACTIVE',
  currentVersionNo: 1,
  versions: [
    {
      versionNo: 1,
      fileName: 'hd-007.pdf',
      mediaType: 'application/pdf',
      sizeBytes: 120_000,
      sha256: 'abc',
      source: 'UPLOAD',
      scanStatus: 'CLEAN',
      createdAt: '2026-12-01T03:00:00Z',
      uploadedBy: null,
    },
  ],
};

const signedRequest: EsignRequest = {
  id: REQ_ID,
  documentId: DOC_ID,
  sourceVersionNo: 1,
  provider: 'FAKE',
  status: 'SIGNED',
  signers: [
    { order: 1, name: 'Trần Thị B', email: 'b@example.vn', status: 'SIGNED', signedAt: '2026-12-02T03:00:00Z', declineReason: null },
  ],
  message: null,
  signedVersionNo: 2,
  evidence: { certificates: [{ subject: 'CN=Trần Thị B', issuer: 'CN=FAKE CA', serial: '0A1B', signingTime: '2026-12-02T03:00:00Z' }], auditTrail: [] },
  failureReason: null,
  requestedBy: null,
  requestedAt: '2026-12-01T04:00:00Z',
  lastCheckedAt: '2026-12-02T03:01:00Z',
  finishedAt: '2026-12-02T03:01:00Z',
};

function panelHandlers() {
  return [
    http.get(`${API}/core/documents`, () => HttpResponse.json([doc])),
    http.get(`${API}/core/document-types`, () => HttpResponse.json([])),
  ];
}

beforeEach(async () => {
  await changeLanguage('en');
});

describe('e-signature', { timeout: 30000 }, () => {
  it('sends the document to the signers in order and lists the requests', async () => {
    const sent: unknown[] = [];
    server.use(
      ...panelHandlers(),
      http.get(`${API}/core/documents/:id/esign-requests`, () => HttpResponse.json(sent.length ? [signedRequest] : [])),
      http.post(`${API}/core/documents/:id/esign`, async ({ params, request }) => {
        expect(params.id).toBe(DOC_ID);
        sent.push(await request.json());
        return HttpResponse.json({ ...signedRequest, status: 'SENT', signedVersionNo: null, evidence: null }, { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<DocumentsPanel ownerEntityType="hr.contract" ownerEntityId={CONTRACT_ID} canManage />, { path: '/core/documents' });

    await user.click(await screen.findByRole('button', { name: 'E-signature of HĐLĐ 007/2026' }));
    expect(await screen.findByText('This document has not been sent for e-signature.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Send for e-signature/ }));

    await user.type(await screen.findByRole('textbox', { name: 'Name of signer 1' }), 'Trần Thị B');
    await user.type(screen.getByRole('textbox', { name: 'E-mail of signer 1' }), 'b@example.vn');
    await user.click(screen.getByRole('button', { name: /Add signer/ }));
    await user.type(await screen.findByRole('textbox', { name: 'Name of signer 2' }), 'Lê Văn C');
    await user.type(screen.getByRole('textbox', { name: 'E-mail of signer 2' }), 'c@example.vn');
    await user.type(screen.getByRole('textbox', { name: 'Message' }), 'Vui lòng ký');
    await user.click(screen.getByRole('button', { name: 'Send' }));

    await waitFor(() =>
      expect(sent).toEqual([
        {
          signers: [
            { name: 'Trần Thị B', email: 'b@example.vn' },
            { name: 'Lê Văn C', email: 'c@example.vn' },
          ],
          message: 'Vui lòng ký',
        },
      ]),
    );
    // the list is refetched: the signed request with its signed version
    expect(await screen.findByText('Version 1 → signed version 2')).toBeInTheDocument();
    expect(screen.getByText('1/1 signed')).toBeInTheDocument();
  });

  it('explains that no e-signature provider is configured', async () => {
    server.use(
      ...panelHandlers(),
      http.get(`${API}/core/documents/:id/esign-requests`, () => HttpResponse.json([])),
      http.post(`${API}/core/documents/:id/esign`, () => problem(503, 'esign-unavailable', 'No provider')),
    );
    const user = userEvent.setup();
    renderPage(<DocumentsPanel ownerEntityType="hr.contract" ownerEntityId={CONTRACT_ID} canManage />, { path: '/core/documents' });

    await user.click(await screen.findByRole('button', { name: 'E-signature of HĐLĐ 007/2026' }));
    await user.click(await screen.findByRole('button', { name: /Send for e-signature/ }));
    await user.type(await screen.findByRole('textbox', { name: 'Name of signer 1' }), 'Trần Thị B');
    await user.type(screen.getByRole('textbox', { name: 'E-mail of signer 1' }), 'b@example.vn');
    await user.click(screen.getByRole('button', { name: 'Send' }));

    expect(await screen.findByText('No e-signature provider is configured.')).toBeInTheDocument();
  });

  it('offers no e-signature to a user who may only read the record', async () => {
    server.use(...panelHandlers());
    renderPage(<DocumentsPanel ownerEntityType="hr.contract" ownerEntityId={CONTRACT_ID} />, { path: '/core/documents' });
    expect(await screen.findByText('HĐLĐ 007/2026')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /E-signature of/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Legal hold of/ })).not.toBeInTheDocument();
  });
});

describe('legal hold', { timeout: 30000 }, () => {
  it('requires a reason before placing a document on hold', async () => {
    const holds: unknown[] = [];
    server.use(
      ...panelHandlers(),
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithExtra(P.DOCUMENT_RETENTION_MANAGE))),
      http.put(`${API}/core/documents/:id/legal-hold`, async ({ params, request }) => {
        holds.push({ id: params.id, body: await request.json() });
        return HttpResponse.json({
          id: DOC_ID,
          title: doc.title,
          documentTypeCode: doc.documentTypeCode,
          retentionClass: 'EMPLOYEE_FILE',
          anchorDate: null,
          dueAt: null,
          legalHold: true,
          status: 'ACTIVE',
        } satisfies DueDocument);
      }),
    );
    const user = userEvent.setup();
    renderPage(<DocumentsPanel ownerEntityType="hr.contract" ownerEntityId={CONTRACT_ID} />, { path: '/core/documents' });

    await user.click(await screen.findByRole('button', { name: 'Legal hold of HĐLĐ 007/2026' }));
    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('button', { name: 'Place on hold' }));
    expect(await within(dialog).findByText('Enter a reason.')).toBeInTheDocument();
    expect(holds).toHaveLength(0);

    await user.type(within(dialog).getByRole('textbox', { name: 'Reason' }), 'Tranh chấp lao động số 12/2026');
    await user.click(within(dialog).getByRole('button', { name: 'Place on hold' }));
    await waitFor(() => expect(holds).toEqual([{ id: DOC_ID, body: { reason: 'Tranh chấp lao động số 12/2026' } }]));
  });
});

const classes: RetentionClassPolicy[] = [
  { retentionClass: 'EMPLOYEE_FILE', paramKey: 'doc.retention.employee_file.years', anchor: 'EVENT_DATE', years: 10, resolved: true, documents: 120, onHold: 1, due: 2 },
  { retentionClass: 'CANDIDATE', paramKey: 'doc.retention.candidate.years', anchor: 'RECORD_DATE', years: null, resolved: false, documents: 40, onHold: 0, due: 0 },
];

const dueDocs: DueDocument[] = [
  { id: DOC_ID, title: 'HĐLĐ 2014', documentTypeCode: 'HR_LABOUR_CONTRACT', retentionClass: 'EMPLOYEE_FILE', anchorDate: '2016-01-31', dueAt: '2026-01-31', legalHold: false, status: 'ACTIVE' },
  { id: '018f0000-0000-7000-8000-0000000009b2', title: 'Quyết định 2015', documentTypeCode: 'HR_DECISION', retentionClass: 'EMPLOYEE_FILE', anchorDate: '2016-03-01', dueAt: '2026-03-01', legalHold: true, status: 'ACTIVE' },
];

describe('document retention page', { timeout: 30000 }, () => {
  it('warns about classes without a period, lists due documents and runs after confirmation', async () => {
    let runs = 0;
    const releases: unknown[] = [];
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithExtra(P.DOCUMENT_RETENTION_MANAGE))),
      http.get(`${API}/core/document-retention/policies`, () => HttpResponse.json(classes)),
      http.get(`${API}/core/document-retention/due`, ({ request }) => {
        expect(new URL(request.url).searchParams.get('withinDays')).toBe('90');
        return HttpResponse.json(dueDocs);
      }),
      http.post(`${API}/core/document-retention/run`, () => {
        runs++;
        return HttpResponse.json({ dueDatesChanged: 1, archived: 2, purged: 1, failed: 0, heldBack: 1 });
      }),
      http.post(`${API}/core/documents/:id/legal-hold/release`, async ({ request }) => {
        releases.push(await request.json());
        return problem(409, 'not-on-hold', 'not on hold');
      }),
    );
    const user = userEvent.setup();
    renderPage(<DocumentRetentionPage />, { path: '/core/documents/retention' });

    expect(await screen.findByText(/Retention period not available: documents of these classes are kept/)).toBeInTheDocument();
    expect(screen.getByText('HĐLĐ 2014')).toBeInTheDocument();
    const heldRow = screen.getByText('Quyết định 2015').closest('tr')!;
    expect(within(heldRow).getByText('On hold')).toBeInTheDocument();

    // releasing a hold also needs a reason, and the server's problem is shown
    await user.click(within(heldRow).getByRole('button', { name: /Release hold/ }));
    const dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByRole('textbox', { name: 'Reason' }), 'Vụ việc đã kết thúc');
    await user.click(within(dialog).getByRole('button', { name: 'Release' }));
    expect(await within(dialog).findByText('The document is not on legal hold.')).toBeInTheDocument();
    expect(releases).toEqual([{ reason: 'Vụ việc đã kết thúc' }]);
    await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));

    // the run is irreversible: nothing happens before the confirmation
    await user.click(screen.getByRole('button', { name: /Run retention now/ }));
    expect(await screen.findByText(/Purging is irreversible/)).toBeInTheDocument();
    expect(runs).toBe(0);
    await user.click(screen.getByRole('button', { name: 'Run now' }));
    expect(await screen.findByText(/2 archived, 1 purged, 0 failed, 1 held back/)).toBeInTheDocument();
    expect(runs).toBe(1);
  });

  it('shows a longer tenant period and flags a shorter one as ignored (CORE-P2-26)', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithExtra(P.DOCUMENT_RETENTION_MANAGE))),
      http.get(`${API}/core/document-retention/policies`, () =>
        HttpResponse.json([
          { ...classes[0]!, retentionClass: 'COMPANY_RECORDS', years: 10, retentionMonths: 150, source: 'TENANT_OVERRIDE', overrideMonths: 150, overrideIgnored: false },
          { ...classes[0]!, retentionClass: 'CONTRACT_RECORDS', years: 10, retentionMonths: 120, source: 'LEGAL_FLOOR', overrideMonths: 60, overrideIgnored: true },
        ] satisfies RetentionClassPolicy[]),
      ),
      http.get(`${API}/core/document-retention/due`, () => HttpResponse.json([])),
    );
    renderPage(<DocumentRetentionPage />, { path: '/core/documents/retention' });

    const longer = (await screen.findByText(/12 years 6 months/)).closest('tr')!;
    expect(within(longer).getByText('Tenant')).toBeInTheDocument();
    const shorter = screen.getByText('Tenant period ignored').closest('tr')!;
    expect(within(shorter).getByText('10 years')).toBeInTheDocument();
  });
});

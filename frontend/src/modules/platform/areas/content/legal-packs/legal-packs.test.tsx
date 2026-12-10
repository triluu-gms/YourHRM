import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { PlatformRoles as R } from '../../../menu';
import { OPERATOR_ID, OTHER_OPERATOR, operatorWith } from '../shared/testing';
import { diffPacks, type PackValue, type PackView, type ParamDefinition, type PublishResult } from './api';
import { LegalPacksPage } from './LegalPacksPage';
import { LegalPackDetailPage } from './LegalPackDetailPage';

const P1 = '018f0000-0000-7000-8000-00000000c001';
const P2 = '018f0000-0000-7000-8000-00000000c002';

const value = (key: string, v: unknown, extra: Partial<PackValue> = {}): PackValue => ({
  id: `${key}-${String(v)}`,
  key,
  validFrom: '2026-07-01',
  validTo: null,
  value: v,
  legalRef: 'Điều 1',
  note: null,
  rows: {},
  ...extra,
});

const pack = (extra: Partial<PackView> = {}): PackView => ({
  id: P2,
  packCode: 'VN',
  version: 2,
  title: 'Nghị định 74/2024',
  status: 'DRAFT',
  legalReferences: [{ doc: '74/2024/ND-CP', issued: '2024-06-30' }],
  supersedesPackId: P1,
  testSuiteRef: null,
  createdBy: OTHER_OPERATOR,
  approvedBy: null,
  publishedAt: null,
  contentSha256: null,
  values: [value('MIN_WAGE.REGION_I', 4960000), value('PIT.FAMILY_DEDUCTION.SELF', 15500000)],
  ...extra,
});

const previous = pack({ id: P1, version: 1, status: 'PUBLISHED', title: 'Gói 2025', supersedesPackId: null, values: [value('MIN_WAGE.REGION_I', 4680000), value('OLD.KEY', 1)] });

const definition: ParamDefinition = {
  key: 'MIN_WAGE.REGION_I',
  domainCode: 'WAGE',
  valueType: 'SCALAR',
  scalarType: 'MONEY',
  unit: 'VND',
  overrideRule: 'FLOOR',
  overrideScope: 'LOCATION',
  descriptionVi: 'Lương tối thiểu vùng I',
  descriptionEn: 'Regional minimum wage I',
};

beforeEach(async () => {
  await changeLanguage('en');
});

describe('diffPacks', () => {
  it('matches values on key and start date', () => {
    const lines = diffPacks(previous.values ?? [], pack().values ?? []);
    expect(lines.map((l) => `${l.kind}:${l.key}`)).toEqual(['CHANGED:MIN_WAGE.REGION_I', 'REMOVED:OLD.KEY', 'ADDED:PIT.FAMILY_DEDUCTION.SELF']);
  });
});

describe('LegalPacksPage', () => {
  it('lists the pack history and creates a draft pack', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      operatorWith(R.LEGAL_AUTHOR),
      http.get(`${API}/platform/legal-packs`, () => HttpResponse.json([pack({ values: null }), previous])),
      http.post(`${API}/platform/legal-packs`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(pack({ id: 'new', version: 3 }), { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<LegalPacksPage />);
    expect(await screen.findByText('Nghị định 74/2024')).toBeInTheDocument();
    expect(screen.getByText('VN v1')).toBeInTheDocument();
    expect(screen.getByText('Published')).toBeInTheDocument();

    await user.click(await screen.findByRole('button', { name: /New draft pack/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Title'), 'Nghị định 2027');
    await user.type(within(drawer).getByLabelText('Document number'), '99/2026/ND-CP');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ title: 'Nghị định 2027', copyFromCurrent: true, legalReferences: [{ doc: '99/2026/ND-CP' }] }));
  });

  it('shows the definitions, and hides authoring from an approver', async () => {
    server.use(
      operatorWith(R.LEGAL_APPROVER),
      http.get(`${API}/platform/legal-packs`, () => HttpResponse.json([])),
      http.get(`${API}/platform/legal-packs/definitions`, () => HttpResponse.json([definition])),
    );
    const user = userEvent.setup();
    renderPage(<LegalPacksPage />);
    await user.click(await screen.findByRole('tab', { name: 'Parameter definitions' }));
    expect(await screen.findByText('Regional minimum wage I')).toBeInTheDocument();
    expect(screen.getByText('Only higher (floor) · Location')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New key/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New draft pack/ })).not.toBeInTheDocument();
  });
});

describe('LegalPackDetailPage', () => {
  it('sends a draft to test and loads the initial VN pack', async () => {
    let testBody: unknown;
    let seedParam: string | null = null;
    server.use(
      operatorWith(R.LEGAL_AUTHOR),
      http.get(`${API}/platform/legal-packs/${P2}`, () => HttpResponse.json(pack())),
      http.post(`${API}/platform/legal-packs/${P2}/seed`, ({ request }) => {
        seedParam = new URL(request.url).searchParams.get('seed');
        return HttpResponse.json({ packId: P2, seed: 'vn-initial-2026', definedKeys: ['A', 'B'], existingKeys: ['C'], conflictingKeys: [], valuesAdded: 42, skippedValues: [] });
      }),
      http.post(`${API}/platform/legal-packs/${P2}/submit-test`, async ({ request }) => {
        testBody = await request.json();
        return HttpResponse.json(pack({ status: 'IN_TEST', testSuiteRef: 'GOLDEN-77' }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<LegalPackDetailPage packId={P2} />);
    expect(await screen.findByText('PIT.FAMILY_DEDUCTION.SELF')).toBeInTheDocument();
    expect(await screen.findByRole('button', { name: /Add value/ })).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Load the initial VN pack' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('42 values added; 2 keys newly defined, 1 already existed.')).toBeInTheDocument();
    expect(seedParam).toBe('vn-initial-2026');

    await user.click(screen.getByRole('button', { name: 'Send to test' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Golden test run'), 'GOLDEN-77');
    await user.click(within(modal).getByRole('button', { name: 'Send to test' }));
    await waitFor(() => expect(testBody).toEqual({ testSuiteRef: 'GOLDEN-77' }));
    expect(await screen.findByText('In test')).toBeInTheDocument();
  });

  it('keeps the author from approving and lets another approver sign off', async () => {
    let approved = false;
    server.use(
      operatorWith(R.LEGAL_APPROVER),
      http.get(`${API}/platform/legal-packs/${P2}`, () => HttpResponse.json(pack({ status: 'IN_TEST', createdBy: OPERATOR_ID }))),
    );
    const { unmount } = renderPage(<LegalPackDetailPage packId={P2} />);
    expect(await screen.findByRole('button', { name: 'Approve' })).toBeDisabled();
    expect(screen.queryByRole('button', { name: 'Send to test' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Add value/ })).not.toBeInTheDocument();
    unmount();

    server.use(
      http.get(`${API}/platform/legal-packs/${P2}`, () => HttpResponse.json(pack({ status: 'IN_TEST' }))),
      http.post(`${API}/platform/legal-packs/${P2}/approve`, () => {
        approved = true;
        return HttpResponse.json(pack({ status: 'APPROVED', approvedBy: OPERATOR_ID }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<LegalPackDetailPage packId={P2} />);
    await user.click(await screen.findByRole('button', { name: 'Approve' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(approved).toBe(true));
    expect(await screen.findByText('Approved')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Publish' })).not.toBeInTheDocument();
  });

  it('publishes an approved pack and lists the override conflicts', async () => {
    const result: PublishResult = {
      pack: pack({ status: 'PUBLISHED', publishedAt: '2026-12-01T03:00:00Z' }),
      changedKeys: ['MIN_WAGE.REGION_I'],
      effectiveDate: '2026-07-01',
      overrideConflicts: [
        {
          tenantId: '018f0000-0000-7000-8000-00000000b001',
          overrideSetId: 'os1',
          overrideVersion: 3,
          key: 'MIN_WAGE.REGION_I',
          legalEntityId: 'le1',
          locationId: null,
          validFrom: '2026-01-01',
          violation: { key: 'MIN_WAGE.REGION_I', statutoryFrom: '2026-07-01', statutory: 4960000, override: 4800000, rule: 'FLOOR' },
        },
      ],
    };
    server.use(
      operatorWith(R.LEGAL_PUBLISHER),
      http.get(`${API}/platform/legal-packs/${P2}`, () => HttpResponse.json(pack({ status: 'APPROVED' }))),
      http.post(`${API}/platform/legal-packs/${P2}/publish`, () => HttpResponse.json(result)),
    );
    const user = userEvent.setup();
    renderPage(<LegalPackDetailPage packId={P2} />);
    await user.click(await screen.findByRole('button', { name: 'Publish' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('1 tenant override breaks the new statute')).toBeInTheDocument();
    expect(screen.getByText('1 key changed. Earliest effect on 01/07/2026.')).toBeInTheDocument();
    expect(screen.getByText('v3')).toBeInTheDocument();
    expect(screen.getByText('Legal entity')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Return to draft' })).not.toBeInTheDocument();
  });

  it('shows a refused action as a problem', async () => {
    server.use(
      operatorWith(R.LEGAL_PUBLISHER),
      http.get(`${API}/platform/legal-packs/${P2}`, () => HttpResponse.json(pack({ status: 'APPROVED' }))),
      http.post(`${API}/platform/legal-packs/${P2}/publish`, () => problem(409, 'invalid-status', 'The pack is not APPROVED')),
    );
    const user = userEvent.setup();
    renderPage(<LegalPackDetailPage packId={P2} />);
    await user.click(await screen.findByRole('button', { name: 'Publish' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('The pack is not APPROVED')).toBeInTheDocument();
  });

  it('compares the pack with the version it supersedes', async () => {
    server.use(
      operatorWith(R.LEGAL_APPROVER),
      http.get(`${API}/platform/legal-packs`, () => HttpResponse.json([pack({ values: null }), { ...previous, values: null }])),
      http.get(`${API}/platform/legal-packs/${P2}`, () => HttpResponse.json(pack({ status: 'PUBLISHED' }))),
      http.get(`${API}/platform/legal-packs/${P1}`, () => HttpResponse.json(previous)),
    );
    const user = userEvent.setup();
    renderPage(<LegalPackDetailPage packId={P2} />);
    await user.click(await screen.findByRole('tab', { name: 'Difference' }));
    expect(await screen.findByText('3 differences from v1')).toBeInTheDocument();
    expect(screen.getByText('4680000')).toBeInTheDocument();
    expect(screen.getByText('Removed')).toBeInTheDocument();
  });
});

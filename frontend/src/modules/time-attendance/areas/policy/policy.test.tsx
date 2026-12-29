import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { PolicyAssignmentRow, PolicySetRow } from './api';
import { PoliciesPage } from './PoliciesPage';

const LE = '018f0000-0000-7000-8000-0000000000a1';
const S1 = '018f0000-0000-7000-8000-0000000000c1';

const set: PolicySetRow = {
  id: S1,
  kind: 'OT_DETECTION',
  code: 'OT-CONFIRM',
  nameVi: 'Phát hiện OT chờ xác nhận',
  nameEn: 'Detected OT to confirm',
  rules: { mode: 'CONFIRM', minBlockMin: 30, roundingMin: 15 },
  status: 'ACTIVE',
  version: 0,
};

const assignment: PolicyAssignmentRow = {
  id: 'a1',
  kind: 'OT_DETECTION',
  policySetId: S1,
  policySetCode: 'OT-CONFIRM',
  targetType: 'LEGAL_ENTITY',
  legalEntityId: LE,
  validFrom: '2027-01-01',
  validTo: null,
  version: 0,
};

const lookups = [
  http.get(`${API}/core/legal-entities`, () =>
    HttpResponse.json([{ id: LE, code: 'LE01', current: { legalNameVi: 'Công ty A', legalNameEn: 'Company A' } }]),
  ),
];

describe('PoliciesPage', () => {
  it('lists policy sets and creates one with the template of its kind', async () => {
    let posted: Record<string, unknown> | null = null;
    server.use(
      ...lookups,
      http.get(`${API}/attendance/policy-sets`, () => HttpResponse.json([set])),
      http.post(`${API}/attendance/policy-sets`, async ({ request }) => {
        posted = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...set, id: 'new', code: posted.code, kind: posted.policyKind }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PoliciesPage />);
    expect(await screen.findByText('OT-CONFIRM')).toBeInTheDocument();
    expect(screen.getByText('Overtime detection')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Add policy set' }));
    await user.type(await screen.findByLabelText('Code'), 'TOL-A');
    await user.type(screen.getByLabelText('Name (Vietnamese)'), 'Dung sai A');
    await user.click(screen.getByRole('button', { name: /save|create/i }));
    await waitFor(() => expect(posted).not.toBeNull());
    expect(posted).toMatchObject({ policyKind: 'TOLERANCE', code: 'TOL-A', nameVi: 'Dung sai A' });
    expect((posted as unknown as { rules: { late: { graceMin: number } } }).rules.late.graceMin).toBe(5);
  });

  it('shows the assignments with their target in Vietnamese', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/attendance/policy-sets`, () => HttpResponse.json([set])),
      http.get(`${API}/attendance/policy-assignments`, () => HttpResponse.json([assignment])),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<PoliciesPage />);
    await user.click(await screen.findByRole('tab', { name: 'Phân bổ' }));
    expect(await screen.findByText('Pháp nhân')).toBeInTheDocument();
    expect(await screen.findByText('LE01 – Công ty A')).toBeInTheDocument();
    expect(screen.getByText('Không thời hạn')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Kết thúc' })).toBeInTheDocument();
  });
});

// Dev3 ta-p2-r2 (D-ta-dev3-04): collective overtime agreements of a legal entity
describe('Overtime agreements tab (Dev3 round 2)', () => {
  it('lists the agreements of the chosen legal entity', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/attendance/policy-sets`, () => HttpResponse.json([set])),
      http.get(`${API}/attendance/legal-entities/${LE}/ot-agreements`, () =>
        HttpResponse.json([
          { id: 'g1', legalEntityId: LE, referenceNo: 'TT-LTG-01/2027', documentId: 'd1', validFrom: '2027-01-01', validTo: null, note: null, version: 0 },
        ]),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PoliciesPage />);
    await user.click(await screen.findByRole('tab', { name: 'Overtime agreements' }));
    expect(await screen.findByText(/collective overtime agreement signed with its employees/)).toBeInTheDocument();
    await user.click(screen.getByRole('combobox', { name: 'Legal entity' }));
    await user.click(await screen.findByText('LE01 – Company A'));
    expect(await screen.findByText('TT-LTG-01/2027')).toBeInTheDocument();
    expect(screen.getByText('Open-ended')).toBeInTheDocument();
  });
});

import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { LiabilityView } from './api';
import { CaseDetailPage } from './CaseDetailPage';
import { LiabilitiesPage, LiabilityDetailPage } from './LiabilityPages';
import { WorkSuspensionsPage } from './WorkSuspensions';

const EMP = '018f0000-0000-7000-8000-0000000000e1';
const CASE = '018f0000-0000-7000-8000-0000000000c1';
const LIAB = '018f0000-0000-7000-8000-0000000000a1';

const liability = (over: Partial<LiabilityView> = {}): LiabilityView => ({
  id: LIAB,
  employmentId: EMP,
  employeeNo: 'NV-001',
  employeeName: 'Nguyễn An',
  disciplineCaseId: CASE,
  incidentDate: '2026-12-05',
  description: 'Broken laptop',
  damageAmount: 20000000,
  compensationAmount: 9000000,
  currencyCode: 'VND',
  monthlyAmount: 3000000,
  firstPayMonth: '2027-01-01',
  instalmentCount: 3,
  capPct: 30,
  capAmount: 2400000,
  capWarning: true,
  status: 'DRAFT',
  plan: [
    { seq: 1, payMonth: '2027-01-01', amount: 3000000 },
    { seq: 2, payMonth: '2027-02-01', amount: 3000000 },
    { seq: 3, payMonth: '2027-03-01', amount: 3000000 },
  ],
  version: 0,
  ...over,
});

describe('LiabilityDetailPage', () => {
  it('shows the plan and the cap warning and submits with the signatory', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/people/liabilities/${LIAB}`, () => HttpResponse.json(liability())),
      http.post(`${API}/people/liabilities/${LIAB}/submit`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(liability({ status: 'PENDING_APPROVAL', version: 1 }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<LiabilityDetailPage liabilityId={LIAB} />);
    expect(await screen.findByText('03/2027')).toBeInTheDocument();
    expect(screen.getByText(/above the legal cap/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Cancel the liability' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Submit for approval' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Signatory'), 'Lê Giám Đốc');
    await user.type(within(drawer).getByLabelText('Signatory title'), 'Giám đốc');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ signatoryName: 'Lê Giám Đốc', signatoryTitle: 'Giám đốc', version: 0 }));
  });

  it('cancels an approved liability with its reason', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/people/liabilities/${LIAB}`, () => HttpResponse.json(liability({ status: 'APPROVED', decisionNo: 'QĐ-BT-01', capWarning: false, version: 2 }))),
      http.post(`${API}/people/liabilities/${LIAB}/cancel`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(liability({ status: 'CANCELLED', version: 3 }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<LiabilityDetailPage liabilityId={LIAB} />);
    expect(await screen.findByText('QĐ-BT-01')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Submit for approval' })).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Cancel the liability' }));
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByText(/closes the payroll deduction order/)).toBeInTheDocument();
    await user.type(within(drawer).getByLabelText('Reason for cancelling'), 'Waived by the employer');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Waived by the employer', version: 2 }));
  });
});

describe('liability from a discipline case', () => {
  it('records a liability linked to the case', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/people/discipline-cases/${CASE}`, () =>
        HttpResponse.json({
          id: CASE,
          employmentId: EMP,
          employeeNo: 'NV0001',
          employeeName: 'Nguyễn Văn An',
          violationDate: '2026-12-01',
          violationCategory: 'FINANCE_ASSET_SECRET',
          limitationDeadline: '2027-12-01',
          status: 'HEARING',
          version: 2,
        }),
      ),
      http.get(`${API}/people/employments/${EMP}/work-suspensions`, () => HttpResponse.json([])),
      http.get(`${API}/people/employments/${EMP}/liabilities`, () => HttpResponse.json([liability({ disciplineCaseId: null })])),
      http.post(`${API}/people/liabilities`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(liability(), { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CaseDetailPage caseId={CASE} />);
    // the employment's liability of another case is not listed on this case
    expect(await screen.findByText('No material liability')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Record a liability' }));
    const drawer = await screen.findByRole('dialog');
    const incident = within(drawer).getByLabelText('Incident date');
    await user.click(incident);
    await user.type(incident, '05/12/2026{Enter}');
    await user.type(within(drawer).getByLabelText('Description'), 'Broken laptop');
    await user.type(within(drawer).getByLabelText('Damage'), '20000000');
    await user.type(within(drawer).getByLabelText('Compensation'), '9000000');
    await user.type(within(drawer).getByLabelText('Monthly deduction'), '3000000');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toMatchObject({
        employmentId: EMP,
        disciplineCaseId: CASE,
        incidentDate: '2026-12-05',
        description: 'Broken laptop',
        damageAmount: 20000000,
        compensationAmount: 9000000,
        monthlyAmount: 3000000,
      }),
    );
    expect((body as { firstPayMonth: string }).firstPayMonth).toMatch(/^\d{4}-\d{2}-01$/);
  });
});

describe('tenant-wide lists (P2C Dev8, gap 1)', () => {
  it('lists the liabilities in scope with the employee, paged', async () => {
    const seen: URLSearchParams[] = [];
    server.use(
      http.get(`${API}/people/liabilities`, ({ request }) => {
        seen.push(new URL(request.url).searchParams);
        return HttpResponse.json({ items: [liability()], total: 1, page: 0, size: 20 });
      }),
    );
    await changeLanguage('en');
    renderPage(<LiabilitiesPage />);
    expect(await screen.findByText('NV-001 · Nguyễn An')).toBeInTheDocument();
    expect(seen[0]?.get('size')).toBe('20');
    expect(seen[0]?.get('page')).toBe('0');
  });

  it('lists the work suspensions in scope with the employee and the case link', async () => {
    server.use(
      http.get(`${API}/people/work-suspensions`, () =>
        HttpResponse.json({
          items: [
            {
              id: '018f0000-0000-7000-8000-0000000000f1',
              employmentId: EMP,
              employeeNo: 'NV-002',
              employeeName: 'Trần Bình',
              caseId: CASE,
              fromDate: '2026-12-10',
              toDate: '2026-12-20',
              days: 11,
              specialCase: false,
              advancePct: 50,
              reason: 'Investigating',
              status: 'ACTIVE',
              version: 0,
            },
          ],
          total: 1,
          page: 0,
          size: 20,
        }),
      ),
    );
    await changeLanguage('en');
    renderPage(<WorkSuspensionsPage />);
    expect(await screen.findByText('NV-002 · Trần Bình')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Open the case' })).toBeInTheDocument();
  });
});

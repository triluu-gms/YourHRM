import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { AssignmentView } from './api';
import { isGrantRequest, type GrantRequestView, type SodRule, type UserConflict } from './p2Api';
import { GrantRequestsPage, grantPeriod } from './GrantRequestsPage';
import { SodRulesPage } from './SodRulesPage';

const REQ = '018f0000-0000-7000-8000-0000000005a1';
const USER = '018f0000-0000-7000-8000-0000000005b1';
const ROLE = '018f0000-0000-7000-8000-0000000005c1';

const request: GrantRequestView = {
  id: REQ,
  userId: USER,
  userLogin: 'an@acme.vn',
  roleId: ROLE,
  roleCode: 'USER_ADMIN',
  roleName: 'Quản trị người dùng',
  scopeType: 'TENANT',
  scopeIds: [],
  includeSubtree: true,
  validFrom: '2026-12-22',
  validTo: '2027-01-21',
  reason: 'Thay HR nghỉ phép',
  status: 'PENDING',
  workflowInstanceId: '018f0000-0000-7000-8000-0000000005d1',
  assignmentId: null,
  sodWarnings: null,
  requestedBy: USER,
  createdAt: '2026-12-22T02:00:00Z',
  decidedAt: null,
  decisionNote: null,
};

describe('grant helpers', () => {
  it('tells a pending request (202) from an assignment (201)', () => {
    expect(isGrantRequest(request)).toBe(true);
    const assignment = { id: REQ, roleId: ROLE, roleCode: 'LE_VIEWER', activeToday: true } as unknown as AssignmentView;
    expect(isGrantRequest(assignment)).toBe(false);
  });

  it('formats the validity with an open end', () => {
    expect(grantPeriod({ validFrom: '2026-12-22', validTo: null }, 'open-ended')).toBe('22/12/2026 – open-ended');
    expect(grantPeriod({ validFrom: '2026-12-22', validTo: '2027-01-21' }, 'x')).toBe('22/12/2026 – 21/01/2027');
  });
});

describe('GrantRequestsPage', () => {
  it('lists pending requests and withdraws one', async () => {
    const withdrawn: string[] = [];
    server.use(
      http.get(`${API}/core/role-grant-requests`, () => HttpResponse.json([request])),
      http.post(`${API}/core/role-grant-requests/:id/withdraw`, ({ params }) => {
        withdrawn.push(params.id as string);
        return HttpResponse.json({ ...request, status: 'WITHDRAWN' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<GrantRequestsPage />, { path: '/core/access/grant-requests' });

    const row = (await screen.findByText('an@acme.vn')).closest('tr')!;
    expect(within(row).getByText('USER_ADMIN – Quản trị người dùng')).toBeInTheDocument();
    expect(within(row).getByText('Pending')).toBeInTheDocument();
    await user.click(within(row).getByRole('button', { name: 'Withdraw' }));
    await user.click(await screen.findByRole('button', { name: /ok|yes|confirm|đồng ý/i }));
    await waitFor(() => expect(withdrawn).toEqual([REQ]));
  }, 20_000);
});

describe('SodRulesPage', () => {
  const rule: SodRule = {
    id: '018f0000-0000-7000-8000-0000000005e1',
    code: 'PAY_PREP_APPROVE',
    name: 'Prepare vs approve payroll',
    ruleType: 'PERMISSION_PAIR',
    permissionA: 'pay.run.calculate',
    permissionB: 'pay.run.approve',
    processTypeCode: null,
    enforcement: 'BLOCK',
    system: true,
    status: 'ACTIVE',
    version: 0,
  };
  const conflict: UserConflict = {
    userId: USER,
    login: 'an@acme.vn',
    displayName: 'Nguyễn An',
    ruleCode: 'PAY_PREP_APPROVE',
    ruleName: rule.name,
    enforcement: 'BLOCK',
    permissionA: rule.permissionA,
    permissionB: rule.permissionB,
    rolesA: ['PAYROLL_CLERK'],
    rolesB: ['PAYROLL_APPROVER'],
  };

  it('shows rules (system rules cannot be deleted) and the conflict report', async () => {
    server.use(
      http.get(`${API}/core/sod-rules`, () => HttpResponse.json([rule])),
      http.get(`${API}/core/sod-rules/conflicts`, () => HttpResponse.json([conflict])),
      http.get(`${API}/core/permissions`, () => HttpResponse.json([])),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<SodRulesPage />, { path: '/core/sod-rules' });

    const row = (await screen.findByText('PAY_PREP_APPROVE')).closest('tr')!;
    expect(within(row).getByText('System')).toBeInTheDocument();
    expect(within(row).getByText('Block')).toBeInTheDocument();
    expect(within(row).queryByText('✕')).not.toBeInTheDocument();
    // CORE-P2-30: SAME_ACTOR rules are directional; the screen says so
    expect(screen.getByTestId('sod-same-actor-hint')).toHaveTextContent(/directional.*create two rules \(A→B and B→A\)/);

    await user.click(screen.getByRole('tab', { name: 'Current conflicts' }));
    expect(await screen.findByText('Nguyễn An')).toBeInTheDocument();
    expect(screen.getByText('PAYROLL_CLERK')).toBeInTheDocument();
  }, 20_000);
});

describe('SodRulesPage (VI)', () => {
  it('explains that same-actor rules are directional (CORE-P2-30)', async () => {
    server.use(
      http.get(`${API}/core/sod-rules`, () => HttpResponse.json([])),
      http.get(`${API}/core/permissions`, () => HttpResponse.json([])),
    );
    await changeLanguage('vi');
    renderPage(<SodRulesPage />, { path: '/core/sod-rules' });
    expect(await screen.findByTestId('sod-same-actor-hint')).toHaveTextContent(/có hướng.*tạo hai quy tắc/);
    await changeLanguage('en');
  }, 20_000);
});

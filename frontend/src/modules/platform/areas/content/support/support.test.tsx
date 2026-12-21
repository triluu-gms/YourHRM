import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { PlatformRoles as R } from '../../../menu';
import { OPERATOR_ID, OTHER_OPERATOR, TENANT_A, TENANT_B, operatorWith, tenantsHandler } from '../shared/testing';
import { breakGlassActions, minutesLeft, type BreakGlassView, type GrantView, type TicketView } from './api';
import { BreakGlassRequestsPage } from './BreakGlassRequestsPage';
import { ImpersonationPanel } from './ImpersonationPanel';
import { SupportGrantsPage } from './SupportGrantsPage';
import { BreakGlassPage } from './BreakGlassPage';
import { SupportDeskPage } from './SupportDeskPage';

const grant = (extra: Partial<GrantView> = {}): GrantView => ({
  id: 'g1',
  tenantId: TENANT_A,
  operatorId: OPERATOR_ID,
  operatorName: 'Minh',
  ticketRef: 'SUP-101',
  modules: ['pay'],
  accessMode: 'READ',
  includesSensitive: false,
  reason: 'Payslip totals differ',
  requestedHours: 8,
  status: 'REQUESTED',
  decidedBy: null,
  decidedAt: null,
  decisionNote: null,
  validFrom: null,
  validTo: null,
  workflowInstanceId: 'w1',
  firstUsedAt: null,
  endedAt: null,
  endReason: null,
  sessionSummary: null,
  createdAt: '2026-12-08T02:00:00Z',
  ...extra,
});

/** Picks an option of an Ant Design select opened through its label. */
async function pick(user: ReturnType<typeof userEvent.setup>, container: HTMLElement, label: string, option: string) {
  await user.click(within(container).getByLabelText(label));
  await user.click(await screen.findByTitle(option));
}

beforeEach(async () => {
  await changeLanguage('en');
});

describe('minutesLeft', () => {
  it('counts down to the due instant', () => {
    expect(minutesLeft('2026-12-09T10:00:00Z', Date.parse('2026-12-09T08:30:00Z'))).toBe(90);
    expect(minutesLeft(null)).toBeNull();
  });
});

describe('SupportGrantsPage', () => {
  it('lists my grants, requests a new one and withdraws a pending request', async () => {
    let body: Record<string, unknown> | undefined;
    let ended = '';
    server.use(
      operatorWith(R.SUPPORT_AGENT),
      tenantsHandler,
      http.get(`${API}/platform/support/grants`, () =>
        HttpResponse.json([grant(), grant({ id: 'g2', tenantId: TENANT_B, ticketRef: 'SUP-90', status: 'EXPIRED', endedAt: '2026-12-01T00:00:00Z', endReason: 'EXPIRED' })]),
      ),
      http.post(`${API}/platform/support/grants`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(grant({ id: 'g3' }), { status: 201 });
      }),
      http.post(`${API}/platform/support/grants/:tenantId/:id/end`, ({ params }) => {
        ended = `${String(params.tenantId)}/${String(params.id)}`;
        return HttpResponse.json(grant({ status: 'REQUESTED', endedAt: '2026-12-09T00:00:00Z', endReason: 'WITHDRAWN' }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<SupportGrantsPage />);
    expect(await screen.findByText('SUP-101')).toBeInTheDocument();
    expect(await screen.findByText('Công ty Bình Minh')).toBeInTheDocument();
    // only the open request can be withdrawn
    expect(await screen.findAllByRole('button', { name: 'Withdraw' })).toHaveLength(1);
    await user.click(screen.getByRole('button', { name: 'Withdraw' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(ended).toBe(`${TENANT_A}/g1`));

    await user.click(screen.getByRole('button', { name: /Request support access/ }));
    const drawer = await screen.findByRole('dialog');
    await pick(user, drawer, 'Tenant', 'Công ty An Phát (anphat)');
    await user.type(within(drawer).getByLabelText('Ticket'), 'SUP-200');
    await user.click(within(drawer).getByRole('checkbox', { name: 'Payroll' }));
    await user.type(within(drawer).getByLabelText('Reason'), 'Check the PIT');
    await user.click(within(drawer).getByRole('button', { name: 'Send request' }));
    await waitFor(() =>
      expect(body).toEqual({ tenantId: TENANT_A, ticketRef: 'SUP-200', modules: ['pay'], accessMode: 'READ', includesSensitive: false, allowsImpersonation: false, hours: 8, reason: 'Check the PIT' }),
    );
  });

  it('offers no request or end to an operator without the support role', async () => {
    server.use(operatorWith(R.SECURITY_OFFICER), tenantsHandler, http.get(`${API}/platform/support/grants`, () => HttpResponse.json([grant({ status: 'ACTIVE' })])));
    renderPage(<SupportGrantsPage />);
    expect(await screen.findByText('SUP-101')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Request support access/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'End' })).not.toBeInTheDocument();
  });
});

describe('BreakGlassPage', () => {
  it('refuses yourself as second approver and records the access', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      operatorWith(R.SECURITY_OFFICER),
      tenantsHandler,
      http.post(`${API}/platform/support/break-glass`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(
          [
            { id: 'a1', occurredAt: '2026-12-09T01:00:00Z', operatorId: OPERATOR_ID, accessType: 'BREAK_GLASS', ticketRef: 'INC-9', action: 'SESSION_START', modules: [], tenantId: TENANT_A },
            { id: 'a2', occurredAt: '2026-12-09T02:00:00Z', operatorId: OPERATOR_ID, accessType: 'BREAK_GLASS', ticketRef: 'INC-9', action: 'SESSION_END', modules: [], tenantId: TENANT_A },
          ],
          { status: 201 },
        );
      }),
    );
    const user = userEvent.setup();
    const { container } = renderPage(<BreakGlassPage />);
    await screen.findByText('Record a break-glass access');
    await pick(user, container, 'Affected tenants', 'Công ty An Phát (anphat)');
    await user.type(screen.getByLabelText('Incident reference'), 'INC-9');
    await user.type(screen.getByLabelText('Reason'), 'Database outage');
    await user.type(screen.getByLabelText("Second approver's operator id"), OPERATOR_ID);
    await user.click(screen.getByRole('button', { name: 'Record' }));
    expect(await screen.findByText('The second approver must be someone else')).toBeInTheDocument();
    expect(body).toBeUndefined();
    await user.clear(screen.getByLabelText("Second approver's operator id"));
    await user.type(screen.getByLabelText("Second approver's operator id"), '018f0000-0000-7000-8000-00000000a009');
    await user.type(screen.getByPlaceholderText('Start date'), '09/12/2026 08:00{Enter}');
    await user.type(screen.getByPlaceholderText('End date'), '09/12/2026 09:00{Enter}');
    await user.click(screen.getByRole('button', { name: 'Record' }));
    await waitFor(() => expect(body).toMatchObject({ tenantIds: [TENANT_A], incidentRef: 'INC-9', secondApproverId: '018f0000-0000-7000-8000-00000000a009' }));
    expect(await screen.findByText('SESSION_END')).toBeInTheDocument();
  });
});

const bgr = (extra: Partial<BreakGlassView> = {}): BreakGlassView => ({
  id: 'bg1',
  incidentRef: 'INC-42',
  reason: 'Payroll queue stuck',
  tenantIds: [TENANT_A],
  accessMode: 'READ',
  includesSensitive: false,
  requestedHours: 2,
  requestedBy: OTHER_OPERATOR,
  requestedByName: 'Lan',
  status: 'REQUESTED',
  createdAt: '2026-12-15T01:00:00Z',
  tenants: [],
  ...extra,
});

describe('ImpersonationPanel', () => {
  it('says so when the tenant did not allow it', async () => {
    renderPage(<ImpersonationPanel grant={grant({ status: 'ACTIVE', allowsImpersonation: false })} />);
    expect(await screen.findByText('The tenant did not allow viewing as a user in this grant.')).toBeInTheDocument();
  });

  it('starts a read-only session and lists it', async () => {
    let body: Record<string, unknown> | undefined;
    const user = userEvent.setup();
    const sessions: unknown[] = [];
    server.use(
      http.get(`${API}/platform/support/grants/${TENANT_A}/g1/impersonation`, () => HttpResponse.json(sessions)),
      http.post(`${API}/platform/support/grants/${TENANT_A}/g1/impersonation`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        const s = { id: 's1', tenantId: TENANT_A, supportGrantId: 'g1', impersonatedUserId: body.userAccountId, userName: 'Hoa', reason: 'repro', readWrite: false, startedAt: '2026-12-15T02:00:00Z' };
        sessions.push(s);
        return HttpResponse.json(s, { status: 201 });
      }),
    );
    renderPage(<ImpersonationPanel grant={grant({ status: 'ACTIVE', accessMode: 'READ', allowsImpersonation: true })} />);
    await user.type(await screen.findByLabelText('User account id'), '018f0000-0000-7000-8000-00000000c001');
    await user.type(screen.getByLabelText('Reason'), 'repro');
    expect(screen.getByRole('switch')).toBeDisabled();
    await user.click(screen.getByRole('button', { name: 'View as this user' }));
    await waitFor(() => expect(body).toEqual({ userAccountId: '018f0000-0000-7000-8000-00000000c001', reason: 'repro', readWrite: false }));
    expect(await screen.findByText('Viewing as Hoa')).toBeInTheDocument();
  });
});

describe('breakGlassActions', () => {
  it('lets only a second person decide and only the parties end', () => {
    expect(breakGlassActions(bgr(), OTHER_OPERATOR)).toEqual({ decide: false, cancel: true, end: false, review: false });
    expect(breakGlassActions(bgr(), OPERATOR_ID)).toEqual({ decide: true, cancel: false, end: false, review: false });
    const open = bgr({ status: 'APPROVED', decidedBy: OPERATOR_ID });
    expect(breakGlassActions(open, OPERATOR_ID).end).toBe(true);
    expect(breakGlassActions(open, '018f0000-0000-7000-8000-00000000a099').end).toBe(false);
  });

  it('offers the post-review only to an independent SECURITY_OFFICER (D-dev3-04)', () => {
    const due = bgr({ status: 'APPROVED', decidedBy: OPERATOR_ID, securityReviewRequired: true });
    const outsider = '018f0000-0000-7000-8000-00000000a099';
    expect(breakGlassActions(due, outsider, true).review).toBe(true);
    expect(breakGlassActions(due, outsider, false).review).toBe(false);
    expect(breakGlassActions(due, OPERATOR_ID, true).review).toBe(false);
    expect(breakGlassActions({ ...due, reviewedAt: '2026-12-15T05:00:00Z' }, outsider, true).review).toBe(false);
  });
});

describe('BreakGlassRequestsPage', () => {
  it('shows an overdue security review and sends the review note', async () => {
    let reviewed: unknown;
    server.use(
      operatorWith(R.SECURITY_OFFICER),
      tenantsHandler,
      http.get(`${API}/platform/support/break-glass/requests`, () =>
        HttpResponse.json([
          bgr({ status: 'APPROVED', decidedBy: '018f0000-0000-7000-8000-00000000a077', decidedByName: 'Minh', securityReviewRequired: true, reviewOverdue: true }),
        ]),
      ),
      http.post(`${API}/platform/support/break-glass/requests/bg1/review`, async ({ request }) => {
        reviewed = await request.json();
        return HttpResponse.json(bgr({ status: 'APPROVED', securityReviewRequired: true, reviewedAt: '2026-12-15T05:00:00Z', reviewedByName: 'Me' }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<BreakGlassRequestsPage />);
    expect(await screen.findByText('Review overdue')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Review' }));
    await user.type(await screen.findByLabelText('Decision note'), 'access log checked');
    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('button', { name: 'Review' }));
    await waitFor(() => expect(reviewed).toEqual({ note: 'access log checked' }));
  });

  it('approves another operator\'s request with a note and hides approval of my own', async () => {
    let decided: { url: string; body: unknown } | undefined;
    server.use(
      operatorWith(R.SECURITY_OFFICER),
      tenantsHandler,
      http.get(`${API}/platform/support/break-glass/requests`, () =>
        HttpResponse.json([bgr(), bgr({ id: 'bg2', incidentRef: 'INC-43', requestedBy: OPERATOR_ID, requestedByName: 'Me' })]),
      ),
      http.post(`${API}/platform/support/break-glass/requests/:id/approve`, async ({ request, params }) => {
        decided = { url: String(params.id), body: await request.json() };
        return HttpResponse.json(bgr({ status: 'APPROVED', decidedBy: OPERATOR_ID }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<BreakGlassRequestsPage />);
    expect(await screen.findByText('INC-43')).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: 'Approve' })).toHaveLength(1);
    expect(screen.getByText('Waiting for a second person')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Approve' }));
    await user.type(await screen.findByLabelText('Decision note'), 'bridge call');
    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('button', { name: 'Approve' }));
    await waitFor(() => expect(decided).toEqual({ url: 'bg1', body: { note: 'bridge call' } }));
  });
});

const ticket = (extra: Partial<TicketView['ticket']> = {}): TicketView => ({
  ticket: {
    tenantId: TENANT_A,
    id: 't1',
    ticketNo: 'T-0001',
    severity: 'S1',
    moduleCode: 'pay',
    subject: 'Payroll run stuck',
    description: 'The run is CALCULATING since noon',
    locale: 'vi-VN',
    context: { page: '/payroll/runs' },
    status: 'OPEN',
    createdBy: 'u1',
    createdAt: '2026-12-09T01:00:00Z',
    firstResponseDueAt: '2026-12-09T02:00:00Z',
    resolutionDueAt: '2099-12-09T09:00:00Z',
    firstResponseAt: null,
    resolvedAt: null,
    closedAt: null,
    assignedOperatorId: null,
    updatedAt: '2026-12-09T01:00:00Z',
    ...extra,
  },
  firstResponseBreached: true,
  resolutionBreached: false,
  events: [{ id: 'e1', actorType: 'USER', actorId: 'u1', kind: 'COMMENT', statusTo: null, body: 'Please help', createdAt: '2026-12-09T01:00:00Z' }],
});

describe('SupportDeskPage', () => {
  it('shows the SLA clocks and responds to a ticket', async () => {
    let body: unknown;
    server.use(
      operatorWith(R.PLATFORM_OPS),
      tenantsHandler,
      http.get(`${API}/platform/support/tickets`, () => HttpResponse.json([ticket()])),
      http.get(`${API}/platform/support/tickets/${TENANT_A}/t1`, () => HttpResponse.json(ticket())),
      http.post(`${API}/platform/support/tickets/${TENANT_A}/t1/respond`, async ({ request }) => {
        body = await request.json();
        const v = ticket({ status: 'IN_PROGRESS', firstResponseAt: '2026-12-09T03:00:00Z' });
        return HttpResponse.json({ ...v, events: [...v.events, { id: 'e2', actorType: 'OPERATOR', kind: 'COMMENT', statusTo: 'IN_PROGRESS', body: 'Looking into it', createdAt: '2026-12-09T03:00:00Z' }] });
      }),
    );
    const user = userEvent.setup();
    renderPage(<SupportDeskPage />);
    expect(await screen.findByText('Payroll run stuck')).toBeInTheDocument();
    expect(screen.getByText('SLA breached')).toBeInTheDocument();
    expect(screen.getByText(/h .* min left/)).toBeInTheDocument();

    await user.click(screen.getByText('Payroll run stuck'));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('Please help')).toBeInTheDocument();
    await user.type(within(drawer).getByLabelText('Comment'), 'Looking into it');
    await pick(user, drawer, 'New status', 'In progress');
    await user.click(within(drawer).getByRole('button', { name: 'Send' }));
    await waitFor(() => expect(body).toEqual({ status: 'IN_PROGRESS', comment: 'Looking into it' }));
    expect(await within(drawer).findByText('Looking into it')).toBeInTheDocument();
  });

  it('hides responding from an operator without PLATFORM_OPS', async () => {
    server.use(
      operatorWith(R.SECURITY_OFFICER),
      tenantsHandler,
      http.get(`${API}/platform/support/tickets`, () => HttpResponse.json([ticket()])),
      http.get(`${API}/platform/support/tickets/${TENANT_A}/t1`, () => HttpResponse.json(ticket())),
    );
    const user = userEvent.setup();
    renderPage(<SupportDeskPage />);
    await user.click(await screen.findByText('Payroll run stuck'));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('Please help')).toBeInTheDocument();
    expect(within(drawer).queryByRole('button', { name: 'Send' })).not.toBeInTheDocument();
  });
});

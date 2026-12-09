import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { PlatformRoles as R } from '../../../menu';
import { OPERATOR_ID, TENANT_A, TENANT_B, operatorWith, tenantsHandler } from '../shared/testing';
import { minutesLeft, type GrantView, type TicketView } from './api';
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
      expect(body).toEqual({ tenantId: TENANT_A, ticketRef: 'SUP-200', modules: ['pay'], accessMode: 'READ', includesSensitive: false, hours: 8, reason: 'Check the PIT' }),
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

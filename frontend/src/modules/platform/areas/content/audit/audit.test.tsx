import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { PlatformRoles as R } from '../../../menu';
import { OPERATOR_ID, TENANT_A, operatorWith, tenantsHandler } from '../shared/testing';
import { PlatformAuditPage } from './PlatformAuditPage';

beforeEach(async () => {
  await changeLanguage('en');
});

describe('PlatformAuditPage', () => {
  it('searches the events and verifies the chain', async () => {
    const actions: (string | null)[] = [];
    let verify = { lastSeq: 1200, firstBroken: null as number | null, unsealed: 3 };
    server.use(
      operatorWith(R.SECURITY_OFFICER),
      tenantsHandler,
      http.get(`${API}/platform/audit/events`, ({ request }) => {
        actions.push(new URL(request.url).searchParams.get('action'));
        return HttpResponse.json([
          { id: 'e1', occurredAt: '2026-12-08T02:00:00Z', actorType: 'OPERATOR', actorId: OPERATOR_ID, tenantId: TENANT_A, action: 'support.GrantRequested', detail: { ticket: 'SUP-1' }, clientIp: '10.0.0.1', chainSeq: 1200, sealedAt: '2026-12-08T02:01:00Z' },
        ]);
      }),
      http.get(`${API}/platform/audit/verify`, () => HttpResponse.json(verify)),
    );
    const user = userEvent.setup();
    renderPage(<PlatformAuditPage />);
    expect(await screen.findByText('support.GrantRequested')).toBeInTheDocument();
    expect(await screen.findByText('Công ty An Phát')).toBeInTheDocument();

    await user.type(screen.getByPlaceholderText('Action'), 'masterdata.ReleasePublished');
    await user.click(screen.getByRole('button', { name: 'Search' }));
    await waitFor(() => expect(actions).toContain('masterdata.ReleasePublished'));

    await user.click(screen.getByRole('button', { name: 'Verify the chain' }));
    expect(await screen.findByText('The chain is intact up to no. 1.200')).toBeInTheDocument();
    expect(screen.getByText('3 events not sealed yet')).toBeInTheDocument();

    verify = { lastSeq: 1200, firstBroken: 517, unsealed: 0 };
    await user.click(screen.getByRole('button', { name: 'Verify the chain' }));
    expect(await screen.findByText('The chain is broken from no. 517')).toBeInTheDocument();
  });

  it('reports operator access across tenants', async () => {
    server.use(
      operatorWith(R.SECURITY_OFFICER),
      tenantsHandler,
      http.get(`${API}/platform/audit/events`, () => HttpResponse.json([])),
      http.get(`${API}/platform/audit/operator-access`, () =>
        HttpResponse.json([
          { id: 'a1', occurredAt: '2026-12-08T03:00:00Z', operatorId: OPERATOR_ID, operatorName: 'Minh', accessType: 'BREAK_GLASS', supportGrantId: null, ticketRef: 'INC-9', reason: 'Outage', action: 'SESSION_START', modules: [], tenantId: TENANT_A },
        ]),
      ),
    );
    const user = userEvent.setup();
    renderPage(<PlatformAuditPage />);
    await user.click(await screen.findByRole('tab', { name: 'Operator access' }));
    expect(await screen.findByText('INC-9')).toBeInTheDocument();
    expect(screen.getByText('Break-glass')).toBeInTheDocument();
    expect(screen.getByText('Minh')).toBeInTheDocument();
  });
});

import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { PlatformRoles as R } from '../../menu';
import { parseCounts, type Cluster, type TierMove } from './tiers/api';
import { operator, renderConsole, sessionHandler } from './testing';

const T1 = '018f0000-0000-7000-8000-0000000001a1';
const M1 = '018f0000-0000-7000-8000-0000000002a1';
const M2 = '018f0000-0000-7000-8000-0000000002a2';

const clusters: Cluster[] = [
  { id: 'pool-1', kind: 'POOL', region: 'vn-dc1', status: 'ACTIVE', capacityEmployees: 50000, tenants: 12, createdAt: '2026-01-01T00:00:00Z' },
  { id: 'ded-acme', kind: 'DEDICATED', region: 'vn-dc1', status: 'ACTIVE', capacityEmployees: null, tenants: 0, createdAt: '2026-12-01T00:00:00Z' },
];

const move = (id: string, extra: Partial<TierMove>): TierMove => ({
  id,
  tenantId: T1,
  rehearsal: false,
  fromCluster: 'pool-1',
  fromTier: 'SHARED',
  toCluster: 'ded-acme',
  toTier: 'DEDICATED',
  status: 'PLANNED',
  plannedStart: '2027-01-10T15:00:00Z',
  maxDowntimeMinutes: 120,
  withinWindow: true,
  createdAt: '2026-12-20T00:00:00Z',
  ...extra,
});

describe('parseCounts', () => {
  it('reads "table,count" lines and JSON objects and refuses anything else', () => {
    expect(parseCounts('hr.person,120\ncore.org_unit; 5\n')).toEqual({ 'hr.person': 120, 'core.org_unit': 5 });
    expect(parseCounts('{"hr.person": 120}')).toEqual({ 'hr.person': 120 });
    expect(parseCounts('hr.person')).toBeNull();
    expect(parseCounts('{"a": "x"}')).toBeNull();
    expect(parseCounts('  ')).toBeNull();
  });
});

describe('TierMovesPage', () => {
  it('lists clusters and moves, freezes a planned real move and verifies the counts of a frozen one', async () => {
    await changeLanguage('en');
    let frozen = '';
    let verifyBody: Record<string, unknown> | undefined;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/ops/clusters`, () => HttpResponse.json(clusters)),
      http.get(`${API}/platform/ops/tier-moves`, () =>
        HttpResponse.json([move(M1, {}), move(M2, { status: 'FROZEN', frozenAt: '2027-01-10T15:00:00Z' })]),
      ),
      http.post(`${API}/platform/ops/tier-moves/:id/freeze`, ({ params }) => {
        frozen = String(params.id);
        return HttpResponse.json(move(M1, { status: 'FROZEN' }));
      }),
      http.post(`${API}/platform/ops/tier-moves/:id/verify`, async ({ request }) => {
        verifyBody = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(move(M2, { status: 'VERIFIED' }));
      }),
    );
    renderConsole('/platform/ops/tier-moves');

    expect(await screen.findByText('pool-1')).toBeInTheDocument();
    expect(screen.getAllByText('ded-acme').length).toBeGreaterThan(0);

    await userEvent.click(await screen.findByRole('button', { name: 'Freeze' }));
    await waitFor(() => expect(frozen).toBe(M1));

    await userEvent.click(screen.getByRole('button', { name: 'Verify counts' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('Verify the copy to ded-acme')).toBeInTheDocument();
    await userEvent.type(within(dialog).getByLabelText('Copy started (Vietnam time)'), '2027-01-10T22:05');
    await userEvent.type(within(dialog).getByLabelText('Copy finished (Vietnam time)'), '2027-01-10T22:40');
    await userEvent.type(within(dialog).getByLabelText('Row counts at the source'), 'hr.person,120');
    await userEvent.type(within(dialog).getByLabelText('Row counts at the target'), 'hr.person,120');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Verify counts' }));

    await waitFor(() => expect(verifyBody).toBeDefined());
    expect(verifyBody).toMatchObject({
      copyStartedAt: '2027-01-10T15:05:00.000Z',
      copyFinishedAt: '2027-01-10T15:40:00.000Z',
      sourceCounts: { 'hr.person': 120 },
      targetCounts: { 'hr.person': 120 },
    });
  });

  it('asks for the identity step before switching a real move that changes tier', async () => {
    await changeLanguage('en');
    let switchBody: unknown;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/ops/clusters`, () => HttpResponse.json(clusters)),
      http.get(`${API}/platform/ops/tier-moves`, () => HttpResponse.json([move(M1, { status: 'VERIFIED' })])),
      http.post(`${API}/platform/ops/tier-moves/:id/switch`, async ({ request }) => {
        switchBody = await request.json();
        return HttpResponse.json(move(M1, { status: 'DONE' }));
      }),
    );
    renderConsole('/platform/ops/tier-moves');

    await userEvent.click(await screen.findByRole('button', { name: 'Switch' }));
    const dialog = await screen.findByRole('dialog');
    const ok = within(dialog).getByRole('button', { name: 'Switch' });
    await userEvent.click(ok);
    expect(switchBody).toBeUndefined();
    await userEvent.type(within(dialog).getByRole('textbox'), 'Realm acme created, users migrated');
    await userEvent.click(ok);
    await waitFor(() => expect(switchBody).toEqual({ identityStep: 'Realm acme created, users migrated' }));
  });
});

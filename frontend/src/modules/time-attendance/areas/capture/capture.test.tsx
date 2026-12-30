import { describe, expect, it } from 'vitest';
import dayjs from 'dayjs';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { meWith } from '@/test/fixtures';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { AttendancePermissions as P } from '../../permissions';
import type { CheckInOptions, CheckInView, ConnectorView } from './api';
import { MyCheckInPage } from './MyCheckInPage';
import { CheckInReviewPage } from './CheckInReviewPage';
import { GeofencesPage, formatWifi, parseWifi } from './GeofencesPage';
import { ConnectorsPage } from './ConnectorsPage';

const EMP = '018f0000-0000-7000-8000-0000000000e1';
const CAP = '018f0000-0000-7000-8000-0000000000c1';
const DEV = '018f0000-0000-7000-8000-0000000000d1';
const LE = '018f0000-0000-7000-8000-0000000000f1';

const lookups = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE1', current: { legalNameVi: 'Công ty A' } }])),
  http.get(`${API}/core/locations`, () => HttpResponse.json([])),
  http.get(`${API}/core/org-units`, () => HttpResponse.json([])),
  http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [], total: 0, page: 0, size: 200 })),
];

const held: CheckInView = {
  id: CAP,
  employmentId: EMP,
  channel: 'MOBILE',
  capturedAt: '2026-12-22T01:02:00Z',
  direction: 'IN',
  outcome: 'REVIEW',
  reasons: ['OUTSIDE_ZONE'],
  distanceM: 1100,
  mockLocation: false,
  integrityFlags: [],
  hasSelfie: false,
  reviewStatus: 'PENDING',
  sensitivePurged: false,
};

const options = (over: Partial<CheckInOptions> = {}): CheckInOptions => ({
  employmentId: EMP,
  mobileEnabled: false,
  webEnabled: true,
  webAllowed: true,
  zoneMode: 'GEOFENCE_OR_WIFI',
  selfieRequired: false,
  livenessRequired: false,
  locationConsent: false,
  selfieConsent: false,
  today: [],
  ...over,
});

describe('MyCheckInPage', () => {
  it('retries a failed press with the same client reference and shows the result', async () => {
    const refs: string[] = [];
    let calls = 0;
    server.use(
      http.get(`${API}/attendance/me/check-in`, () => HttpResponse.json(options())),
      http.post(`${API}/attendance/me/check-ins/web`, async ({ request }) => {
        const b = (await request.json()) as { clientRef: string; direction: string };
        refs.push(b.clientRef);
        calls += 1;
        if (calls === 1) return problem(503, 'service-unavailable');
        return HttpResponse.json({
          captureId: CAP, replay: false, channel: 'WEB', outcome: 'ACCEPTED', reasons: [], direction: b.direction,
          punchAt: '2026-12-23T01:00:00Z', workDate: '2026-12-23', locationKept: false, selfieKept: false,
        });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyCheckInPage />);

    const button = await screen.findByRole('button', { name: /Check in/ });
    await waitFor(() => expect(button).toBeEnabled());
    await user.click(button);
    expect(await screen.findByText(/Could not send/)).toBeInTheDocument();
    await user.click(button);
    expect(await screen.findByText(/Check-in recorded at/)).toBeInTheDocument();
    expect(refs).toHaveLength(2);
    expect(refs[0]).toBe(refs[1]);
  }, 30_000);

  it('explains a disabled channel in Vietnamese', async () => {
    server.use(http.get(`${API}/attendance/me/check-in`, () => HttpResponse.json(options({ webEnabled: false }))));
    await changeLanguage('vi');
    renderPage(<MyCheckInPage />);
    expect(await screen.findByText('Chấm công trên web chưa được bật cho pháp nhân của bạn.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Chấm công vào/ })).toBeDisabled();
  }, 30_000);
});

describe('CheckInReviewPage', () => {
  it('accepts, rejects with a note and shows the audited location', async () => {
    const decisions: unknown[] = [];
    let sensitiveReads = 0;
    server.use(
      ...lookups,
      http.get(`${API}/attendance/check-ins`, () => HttpResponse.json([held])),
      http.post(`${API}/attendance/check-ins/${CAP}/decision`, async ({ request }) => {
        decisions.push(await request.json());
        return HttpResponse.json({ ...held, reviewStatus: 'APPROVED' });
      }),
      http.get(`${API}/attendance/check-ins/${CAP}/sensitive`, () => {
        sensitiveReads += 1;
        return HttpResponse.json({ captureId: CAP, latitude: 21.03, longitude: 105.85, accuracyM: 12, ip: '10.0.0.1', purged: false });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CheckInReviewPage />);

    expect(await screen.findByText('Outside the check-in zone')).toBeInTheDocument();
    expect(sensitiveReads).toBe(0);
    await user.click(screen.getByRole('button', { name: /Accept/ }));
    await waitFor(() => expect(decisions[0]).toEqual({ approve: true }));

    await user.click(screen.getByRole('button', { name: /Reject/ }));
    const modal = await screen.findByRole('dialog');
    const ok = within(modal).getByRole('button', { name: /Reject/ });
    expect(ok).toBeDisabled();
    await user.type(within(modal).getByLabelText('Note'), 'Không có lịch công tác');
    await user.click(ok);
    await waitFor(() => expect(decisions[1]).toEqual({ approve: false, note: 'Không có lịch công tác' }));

    await user.click(screen.getByRole('button', { name: /Show location/ }));
    expect(await screen.findByText('21.03, 105.85')).toBeInTheDocument();
    expect(screen.getByText('This view is recorded in the audit log.')).toBeInTheDocument();
    expect(sensitiveReads).toBeGreaterThanOrEqual(1);
  }, 30_000);

  it('hides the location without the sensitive permission', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.PUNCH_REVIEW))),
      http.get(`${API}/attendance/check-ins`, () => HttpResponse.json([held])),
    );
    await changeLanguage('en');
    renderPage(<CheckInReviewPage />);
    expect(await screen.findByText('Outside the check-in zone')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Show location/ })).not.toBeInTheDocument();
  }, 30_000);
});

describe('GeofencesPage', () => {
  it('parses Wi-Fi lines both ways', () => {
    const w = parseWifi('OFFICE\nGUEST | aa:bb:cc:dd:ee:ff\nAA-BB-CC-00-11-22\n');
    expect(w).toEqual([
      { ssid: 'OFFICE', bssid: null },
      { ssid: 'GUEST', bssid: 'aa:bb:cc:dd:ee:ff' },
      { ssid: null, bssid: 'AA-BB-CC-00-11-22' },
    ]);
    expect(formatWifi(w)).toBe('OFFICE\nGUEST | aa:bb:cc:dd:ee:ff\n | AA-BB-CC-00-11-22');
  });

  it('creates a zone', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/attendance/geofences`, () => HttpResponse.json([])),
      http.post(`${API}/attendance/geofences`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ id: 'g1', ...body, version: 0, wifi: [] });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<GeofencesPage />);

    await user.click(await screen.findByRole('button', { name: /Add zone/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Zone code'), 'hq');
    await user.type(within(drawer).getByLabelText('Zone name'), 'Trụ sở');
    await user.click(within(drawer).getByRole('combobox', { name: 'Legal entity' }));
    await user.click(await screen.findByText('LE1 – Công ty A'));
    await user.type(within(drawer).getByLabelText('Latitude'), '21.028511');
    await user.type(within(drawer).getByLabelText('Longitude'), '105.85202');
    await user.type(within(drawer).getByLabelText('Allowed Wi-Fi'), 'OFFICE');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toMatchObject({
        code: 'HQ',
        name: 'Trụ sở',
        legalEntityId: LE,
        latitude: 21.028511,
        longitude: 105.85202,
        radiusM: 150,
        status: 'ACTIVE',
        wifi: [{ ssid: 'OFFICE', bssid: null }],
      }),
    );
    expect(body).not.toHaveProperty('version');
  }, 30_000);
});

describe('ConnectorsPage', () => {
  it('flags a drifted clock', async () => {
    const c: ConnectorView = {
      deviceId: DEV,
      code: 'ZK1',
      terminalCode: 'T-ZK1',
      connectorType: 'AGENT_PUSH',
      adapterCode: 'ZKTECO_ADMS',
      applyClockCorrection: false,
      status: 'ACTIVE',
      version: 2,
      state: { deviceId: DEV, clockOffsetSec: 600, bufferedCount: 12, lastHeartbeatAt: '2026-12-23T01:00:00Z' },
      clockDrifted: true,
      recentBatches: [],
    };
    server.use(
      http.get(`${API}/attendance/connectors`, () => HttpResponse.json([c])),
      http.get(`${API}/attendance/devices`, () => HttpResponse.json([])),
    );
    await changeLanguage('vi');
    renderPage(<ConnectorsPage />);
    expect(await screen.findByText('ZK1 (T-ZK1)')).toBeInTheDocument();
    expect(screen.getByText(/Lệch giờ · 600 giây/)).toBeInTheDocument();
    expect(screen.getByText('12')).toBeInTheDocument();
  }, 30_000);

  it('issues a credential shown once and revokes one with a reason (P2C BR-ATT-021)', async () => {
    const c: ConnectorView = {
      deviceId: DEV,
      code: 'HK1',
      terminalCode: 'T-HK1',
      connectorType: 'AGENT_PUSH',
      adapterCode: 'HIKVISION_ISAPI',
      applyClockCorrection: false,
      status: 'ACTIVE',
      version: 1,
      state: null,
      clockDrifted: false,
      recentBatches: [],
    };
    const cred = { id: 'k1', deviceId: DEV, label: 'Agent kho', secretHint: 'Ab12', createdAt: '2026-12-29T01:00:00Z', active: true };
    let issued: unknown;
    let revoked: unknown;
    server.use(
      http.get(`${API}/attendance/connectors`, () => HttpResponse.json([c])),
      http.get(`${API}/attendance/devices`, () => HttpResponse.json([])),
      http.get(`${API}/attendance/devices/${DEV}/agent-credentials`, () =>
        HttpResponse.json([
          cred,
          { ...cred, id: 'k0', label: 'Agent cũ', secretHint: 'Old1', active: true, noExpiry: true },
          { ...cred, id: 'k3', label: 'Agent sắp hết', secretHint: 'Soon', active: true, expiringSoon: true, expiresAt: '2027-01-05T16:59:59Z' },
        ]),
      ),
      http.post(`${API}/attendance/devices/${DEV}/agent-credentials`, async ({ request }) => {
        issued = await request.json();
        return HttpResponse.json({ credential: { ...cred, id: 'k2', label: 'Agent 2' }, token: 'yda1.secret-token' }, { status: 201 });
      }),
      http.post(`${API}/attendance/devices/${DEV}/agent-credentials/k1/revoke`, async ({ request }) => {
        revoked = await request.json();
        return HttpResponse.json({ ...cred, active: false, revokedAt: '2026-12-29T02:00:00Z' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ConnectorsPage />);
    await user.click(await screen.findByRole('button', { name: /Credentials/ }));
    const dialog = await screen.findByRole('dialog', { name: 'Credentials of clock HK1' });
    expect(await within(dialog).findByText('Agent kho')).toBeInTheDocument();
    await user.type(within(dialog).getByLabelText('Name'), 'Agent 2');
    await user.click(within(dialog).getByRole('button', { name: 'Issue credential' }));
    // ATT-P2C-05: the form proposes 12 months from today
    expect(within(dialog).getByText('No expiry')).toBeInTheDocument();
    expect(within(dialog).getByText('Expiring soon')).toBeInTheDocument();
    expect(within(dialog).getByText(/at most 24 months/)).toBeInTheDocument();
    await waitFor(() => expect(issued).toMatchObject({ label: 'Agent 2' }));
    const sent = dayjs((issued as { expiresAt: string }).expiresAt);
    expect(sent.diff(dayjs(), 'day')).toBeGreaterThanOrEqual(364);
    expect(sent.diff(dayjs(), 'day')).toBeLessThanOrEqual(366);
    expect(await within(dialog).findByText('yda1.secret-token')).toBeInTheDocument();
    expect(within(dialog).getByText(/shown only once/)).toBeInTheDocument();

    await user.click(within(dialog).getAllByRole('button', { name: 'Revoke' })[0]!);
    const confirm = (await screen.findByText('Revoke credential Agent kho?')).closest('.ant-modal') as HTMLElement;
    await user.type(within(confirm).getByLabelText('Reason for revoking'), 'Máy bị thay');
    await user.click(within(confirm).getByRole('button', { name: 'Revoke' }));
    await waitFor(() => expect(revoked).toEqual({ reason: 'Máy bị thay' }));
  }, 30_000);
});

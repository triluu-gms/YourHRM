import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { Me } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { meSaas } from '../golive/testSupport';
import type { WebhookDelivery, WebhookEventType, WebhookSubscription } from './api';
import { WebhooksPage, eventLabel } from './WebhooksPage';

const asMe = (me: Me) => http.get(`${API}/core/me`, () => HttpResponse.json(me));
const SUB = '018f0000-0000-7000-8000-00000000d001';
const DEL = '018f0000-0000-7000-8000-00000000d101';

const types: WebhookEventType[] = [
  { code: 'employee.created', labelVi: 'Nhân viên được tuyển mới', labelEn: 'Employee hired', readScope: 'employees:read' },
  { code: 'payroll.paid', labelVi: 'Bảng lương đã chi trả', labelEn: 'Payroll paid', readScope: 'payroll:read' },
];
const sub: WebhookSubscription = {
  tenantId: 't',
  id: SUB,
  name: 'HRIS',
  url: 'https://hris.example.vn/hook',
  eventTypes: ['employee.created'],
  legalEntityIds: [],
  secretLast4: 'abcd',
  status: 'ACTIVE',
  createdAt: '2026-12-15T01:00:00Z',
  updatedAt: '2026-12-15T01:00:00Z',
};
const dead: WebhookDelivery = {
  id: DEL,
  subscriptionId: SUB,
  eventId: 'e',
  eventType: 'employee.created',
  payload: '{"id":"e"}',
  status: 'DEAD',
  attempts: 12,
  replays: 0,
  lastHttpStatus: 500,
  createdAt: '2026-12-14T01:00:00Z',
};

beforeEach(async () => {
  server.use(
    asMe(meSaas(P.WEBHOOK_VIEW, P.WEBHOOK_UPDATE)),
    http.get(`${API}/saas/webhooks/event-types`, () => HttpResponse.json(types)),
    http.get(`${API}/saas/webhooks`, () => HttpResponse.json([sub])),
    http.get(`${API}/core/legal-entities`, () => HttpResponse.json([])),
  );
  await changeLanguage('en');
});

describe('eventLabel', () => {
  it('translates known codes only', () => {
    expect(eventLabel(types, 'payroll.paid', 'vi')).toBe('Bảng lương đã chi trả');
    expect(eventLabel(types, 'x.y', 'en')).toBe('x.y');
  });
});

describe('WebhooksPage', () => {
  it('lists subscriptions and creates one showing the signing secret once', async () => {
    let sent: unknown = null;
    server.use(
      http.post(`${API}/saas/webhooks`, async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json({ subscription: sub, secret: 'whsec_SECRET' }, { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<WebhooksPage />);
    expect(await screen.findByText('https://hris.example.vn/hook')).toBeInTheDocument();
    expect(screen.getByText('Employee hired')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /New webhook/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Name'), 'Payroll bridge');
    await user.type(within(drawer).getByLabelText('Endpoint URL'), 'https://pay.example.vn/hook');
    await user.click(within(drawer).getByLabelText(/Payroll paid/));
    await user.click(within(drawer).getByRole('button', { name: /Save/ }));
    expect(await screen.findByTestId('webhook-secret')).toHaveTextContent('whsec_SECRET');
    expect(sent).toMatchObject({ name: 'Payroll bridge', url: 'https://pay.example.vn/hook', eventTypes: ['payroll.paid'] });
  });

  it('replays a dead letter', async () => {
    let replayed = false;
    server.use(
      http.get(`${API}/saas/webhooks/deliveries`, () => HttpResponse.json([dead])),
      http.post(`${API}/saas/webhooks/deliveries/${DEL}/replay`, () => {
        replayed = true;
        return HttpResponse.json({ ...dead, status: 'PENDING' });
      }),
    );
    const user = userEvent.setup();
    renderPage(<WebhooksPage initialTab="dead" />);
    expect(await screen.findByText('Failed (dead letter)')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Replay' }));
    await waitFor(() => expect(replayed).toBe(true));
  });

  it('is read-only without the update permission', async () => {
    server.use(asMe(meSaas(P.WEBHOOK_VIEW)));
    renderPage(<WebhooksPage />);
    expect(await screen.findByText('HRIS')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New webhook/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Pause' })).not.toBeInTheDocument();
  });
});

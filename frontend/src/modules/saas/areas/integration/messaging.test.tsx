import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { Me } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { meSaas } from '../golive/testSupport';
import type { ChannelView, MessageView, MessagingProvider } from './api';
import { MessagingPage } from './MessagingPage';
import { MessagingPreferencesPage } from './MessagingPreferencesPage';

const asMe = (me: Me) => http.get(`${API}/core/me`, () => HttpResponse.json(me));

const providers: MessagingProvider[] = [
  {
    code: 'sim-sms',
    channel: 'SMS',
    nameVi: 'SMS brandname (mô phỏng)',
    nameEn: 'SMS brandname (simulated)',
    simulated: true,
    dataResidency: 'VN',
    credentialFields: [
      { name: 'apiKey', labelVi: 'API key', labelEn: 'API key', required: true },
      { name: 'secretKey', labelVi: 'Secret key', labelEn: 'Secret key', required: true },
    ],
  },
  { code: 'sim-push', channel: 'PUSH', nameVi: 'Push (mô phỏng)', nameEn: 'Push (simulated)', simulated: true, dataResidency: 'OUTSIDE_VN', credentialFields: [] },
];
const sms: ChannelView = {
  channel: 'SMS',
  providerCode: 'sim-sms',
  enabled: false,
  senderName: null,
  senderRegistered: false,
  credentialFields: ['apiKey'],
  credentialsComplete: false,
  eventCodes: [],
  windowStart: '07:00',
  windowEnd: '21:00',
};
const push: ChannelView = { ...sms, channel: 'PUSH', providerCode: 'sim-push', credentialFields: [], credentialsComplete: true };
const suppressed: MessageView = {
  id: '018f0000-0000-7000-8000-00000000f101',
  channel: 'SMS',
  purpose: 'NOTIFICATION',
  eventCode: 'pay.PayrollApprovalDue',
  status: 'SUPPRESSED',
  suppressedReason: 'no-mobile-number',
  attempts: 0,
  createdAt: '2026-12-16T02:00:00Z',
};

beforeEach(async () => {
  server.use(
    asMe(meSaas(P.MESSAGING_CHANNEL_VIEW, P.MESSAGING_CHANNEL_UPDATE)),
    http.get(`${API}/saas/messaging/providers`, () => HttpResponse.json(providers)),
    http.get(`${API}/saas/messaging/channels`, () => HttpResponse.json([sms, push])),
    http.get(`${API}/saas/messaging/messages`, () => HttpResponse.json([suppressed])),
  );
  await changeLanguage('en');
});

describe('MessagingPage', () => {
  it('saves the SMS channel with brandname, events and the tenant window', async () => {
    let sent: unknown = null;
    server.use(
      http.put(`${API}/saas/messaging/channels/SMS`, async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json({ ...sms, enabled: true });
      }),
    );
    const user = userEvent.setup();
    renderPage(<MessagingPage />);
    expect(await screen.findByText('SMS brandname')).toBeInTheDocument();
    expect(screen.getByText('07:00–21:00')).toBeInTheDocument();
    await user.click(screen.getAllByRole('button', { name: 'Settings' })[0]!);
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByText(/Transactional messages only/)).toBeInTheDocument();
    await user.click(within(drawer).getByRole('switch'));
    await user.type(within(drawer).getByLabelText('Brandname'), 'ACME');
    await user.click(within(drawer).getByLabelText('The brandname is registered with the carriers'));
    const start = within(drawer).getByLabelText('From');
    await user.clear(start);
    await user.type(start, '08:00');
    await user.click(within(drawer).getByRole('button', { name: /Save/ }));
    await waitFor(() =>
      expect(sent).toEqual({
        providerCode: 'sim-sms',
        enabled: true,
        senderName: 'ACME',
        senderRegistered: true,
        eventCodes: [],
        windowStart: '08:00',
        windowEnd: '21:00',
      }),
    );
  });

  it('refuses a malformed window time', async () => {
    const user = userEvent.setup();
    renderPage(<MessagingPage />);
    await user.click((await screen.findAllByRole('button', { name: 'Settings' }))[0]!);
    const drawer = await screen.findByRole('dialog');
    const end = within(drawer).getByLabelText('To');
    await user.clear(end);
    await user.type(end, '25:00');
    await user.click(within(drawer).getByRole('button', { name: /Save/ }));
    expect(await within(drawer).findByText('Enter a time as HH:mm.')).toBeInTheDocument();
  });

  it('shows the push warning and the suppression reason in the log', async () => {
    const user = userEvent.setup();
    renderPage(<MessagingPage />);
    await user.click((await screen.findAllByRole('button', { name: 'Settings' }))[1]!);
    expect(await screen.findByText(/a push carries "You have a new notification"/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Cancel/ }));
    await user.click(screen.getByRole('tab', { name: 'Delivery log' }));
    expect(await screen.findByText('No mobile number known')).toBeInTheDocument();
  });

  it('is read-only without the update permission', async () => {
    server.use(asMe(meSaas(P.MESSAGING_CHANNEL_VIEW)));
    renderPage(<MessagingPage />);
    expect(await screen.findByText('SMS brandname')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Settings' })).not.toBeInTheDocument();
  });
});

describe('MessagingPreferencesPage', () => {
  it('saves the opt-outs of optional notifications', async () => {
    let sent: unknown = null;
    server.use(
      asMe(meSaas()),
      http.get(`${API}/saas/messaging/me/opt-outs`, () => HttpResponse.json([{ channel: 'PUSH', category: 'REMINDER' }])),
      http.get(`${API}/saas/messaging/me/push-devices`, () => HttpResponse.json([])),
      http.put(`${API}/saas/messaging/me/opt-outs`, async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json(sent as object);
      }),
    );
    const user = userEvent.setup();
    renderPage(<MessagingPreferencesPage />);
    const pushReminders = await screen.findByLabelText('Push Reminders');
    await waitFor(() => expect(pushReminders).not.toBeChecked());
    expect(screen.getByLabelText('SMS brandname Reminders')).toBeChecked();
    await user.click(screen.getByLabelText('SMS brandname Approvals and tasks'));
    await user.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(sent).toEqual([
        { channel: 'PUSH', category: 'REMINDER' },
        { channel: 'SMS', category: 'WORKFLOW' },
      ]),
    );
  });
});

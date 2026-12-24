import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { unknownPlaceholders, type OverrideEntry, type Preferences, type PreferencesUpdate } from './p2Api';
import { PreferencesPage, preferenceProblem } from './PreferencesPage';
import { TemplateOverridesPage } from './TemplateOverridesPage';

describe('notification p2 helpers', () => {
  it('flags placeholders the event does not declare', () => {
    expect(unknownPlaceholders('Kỳ {{period}} – {{deepLink}}', [{ name: 'period' }])).toEqual([]);
    expect(unknownPlaceholders('{{salary}} {{ period }} {{salary}}', [{ name: 'period' }])).toEqual(['salary']);
  });

  it('mirrors the server rules for mandatory categories', () => {
    expect(preferenceProblem({ mandatory: true, channels: [], digest: false })).toBe('mandatory');
    expect(preferenceProblem({ mandatory: true, channels: ['EMAIL'], digest: true })).toBe('digest');
    expect(preferenceProblem({ mandatory: false, channels: [], digest: false })).toBeNull();
  });
});

const prefs: Preferences = {
  categories: [
    { category: 'SECURITY', mandatory: true, availableChannels: ['EMAIL', 'IN_APP'], channels: ['EMAIL', 'IN_APP'], digest: false, customised: false },
    { category: 'REMINDER', mandatory: false, availableChannels: ['EMAIL', 'IN_APP'], channels: ['EMAIL', 'IN_APP'], digest: false, customised: false },
  ],
  settings: { quietFrom: null, quietTo: null, digestTime: '08:00:00', fallbackChannel: null },
};

describe('PreferencesPage', () => {
  it('switches a category off and puts e-mail in the digest, then saves', async () => {
    const saved: PreferencesUpdate[] = [];
    server.use(
      http.get(`${API}/core/me/notification-preferences`, () => HttpResponse.json(prefs)),
      http.put(`${API}/core/me/notification-preferences`, async ({ request }) => {
        saved.push((await request.json()) as PreferencesUpdate);
        return HttpResponse.json(prefs);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PreferencesPage />, { path: '/core/me/notification-preferences' });

    const reminder = (await screen.findByText('Reminders')).closest('tr')!;
    await user.click(within(reminder).getByRole('switch', { name: 'Put REMINDER in the digest' }));
    const security = screen.getByText('Security').closest('tr')!;
    expect(within(security).getByText('Mandatory')).toBeInTheDocument();
    expect(within(security).getByRole('switch')).toBeDisabled();

    await user.click(screen.getByRole('button', { name: 'Save preferences' }));
    await waitFor(() => expect(saved).toHaveLength(1));
    expect(saved[0]!.categories).toContainEqual({ category: 'REMINDER', channels: ['EMAIL', 'IN_APP'], digest: true });
    expect(saved[0]!.settings?.digestTime).toBe('08:00');
  }, 20_000);

  it('blocks saving a mandatory category without a channel', async () => {
    server.use(http.get(`${API}/core/me/notification-preferences`, () => HttpResponse.json(prefs)));
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PreferencesPage />, { path: '/core/me/notification-preferences' });
    const security = (await screen.findByText('Security')).closest('tr')!;
    for (const box of within(security).getAllByRole('checkbox')) await user.click(box);
    expect(within(security).getByText('Mandatory: keep at least one channel')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Save preferences' })).toBeDisabled();
  }, 20_000);
});

describe('TemplateOverridesPage', () => {
  const entry = (over: Partial<OverrideEntry>): OverrideEntry => ({
    eventCode: 'pay.PayslipPublished',
    category: 'PAYSLIP',
    mandatory: true,
    channel: 'IN_APP',
    locale: 'vi-VN',
    placeholders: [{ name: 'period', kind: 'TEXT' }],
    vendorSubject: 'Phiếu lương {{period}}',
    vendorBody: 'Phiếu lương kỳ {{period}} đã sẵn sàng.',
    vendorBodyFormat: 'TEXT',
    override: null,
    ...over,
  });

  it('marks vendor and company texts and reverts an override', async () => {
    const reverted: string[] = [];
    server.use(
      http.get(`${API}/core/notification-template-overrides`, () =>
        HttpResponse.json([
          entry({}),
          entry({
            locale: 'en-US',
            vendorBody: null,
            vendorSubject: null,
            override: { id: 'o1', templateVersion: 2, subject: 'Payslip', body: 'ACME payslip {{period}}', bodyFormat: 'TEXT', updatedAt: '2026-12-01T00:00:00Z' },
          }),
        ]),
      ),
      http.delete(`${API}/core/notification-template-overrides/:event/:channel/:locale`, ({ params }) => {
        reverted.push(`${params.event as string}/${params.locale as string}`);
        return HttpResponse.json(entry({}));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<TemplateOverridesPage />, { path: '/core/notification-template-overrides' });

    const enRow = (await screen.findByText('en-US')).closest('tr')!;
    expect(within(enRow).getByText('Company (v2)')).toBeInTheDocument();
    const viRow = screen.getByText('vi-VN').closest('tr')!;
    expect(within(viRow).getByText('Vendor default')).toBeInTheDocument();
    expect(within(viRow).queryByRole('button', { name: 'Revert' })).not.toBeInTheDocument();

    await user.click(within(enRow).getByRole('button', { name: 'Revert' }));
    await user.click(await screen.findByRole('button', { name: /ok|yes|confirm|đồng ý/i }));
    await waitFor(() => expect(reverted).toEqual(['pay.PayslipPublished/en-US']));
  }, 20_000);

  it('shows the server message when a template uses a forbidden placeholder', async () => {
    server.use(
      http.get(`${API}/core/notification-template-overrides`, () => HttpResponse.json([entry({})])),
      http.put(`${API}/core/notification-template-overrides/:event/:channel/:locale`, () =>
        problem(422, 'invalid-template', 'Unknown placeholder salary'),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<TemplateOverridesPage />, { path: '/core/notification-template-overrides' });
    const row = (await screen.findByText('vi-VN')).closest('tr')!;
    await user.click(within(row).getByRole('button', { name: 'Edit' }));
    const body = await screen.findByLabelText('Body');
    await user.clear(body);
    await user.type(body, 'Lương {{{{salary}}');
    expect(await screen.findByText('Placeholders the event does not provide: salary')).toBeInTheDocument();
  }, 20_000);
});

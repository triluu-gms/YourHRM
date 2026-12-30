import { afterEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { resetInstallPromptForTests, type BeforeInstallPromptEvent } from '@/shared/pwa';
import { InstallAppWidget } from './InstallAppWidget';
import { WebPushCard } from './WebPushCard';

afterEach(() => resetInstallPromptForTests(null));

describe('PWA widgets (SAAS-P2C-12)', () => {
  it('offers "Install app" only when the browser gave an install prompt', async () => {
    await changeLanguage('en');
    const { unmount } = renderPage(<InstallAppWidget />);
    expect(screen.queryByRole('button', { name: /Install app/ })).not.toBeInTheDocument();
    unmount();
    resetInstallPromptForTests({ prompt: async () => undefined, userChoice: Promise.resolve({ outcome: 'dismissed' }) } as unknown as BeforeInstallPromptEvent);
    renderPage(<InstallAppWidget />);
    expect(await screen.findByRole('button', { name: /Install app/ })).toBeInTheDocument();
  });

  it('explains that this browser cannot receive push (jsdom has no PushManager)', async () => {
    server.use(http.get(`${API}/saas/messaging/me/web-push`, () => HttpResponse.json({ enabled: true, publicKey: 'BKey', channelEnabled: true })));
    await changeLanguage('vi');
    renderPage(<WebPushCard />);
    expect(await screen.findByText(/Trình duyệt này không hỗ trợ thông báo đẩy/)).toBeInTheDocument();
    expect(screen.getByText(/chỉ mang nội dung chung/)).toBeInTheDocument();
  });
});

// SAAS-P2C-12: check-in through the PWA is online only (no offline queue, BR-SAAS-078 deferred to native)
import { afterEach, describe, expect, it } from 'vitest';
import { act } from 'react';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { MyCheckInPage } from './MyCheckInPage';

const options = {
  employmentId: '018f0000-0000-7000-8000-0000000000e1',
  mobileEnabled: false,
  webEnabled: true,
  webAllowed: true,
  zoneMode: 'GEOFENCE_OR_WIFI',
  selfieRequired: false,
  livenessRequired: false,
  locationConsent: false,
  selfieConsent: false,
  today: [],
};

function setOnline(value: boolean) {
  Object.defineProperty(window.navigator, 'onLine', { configurable: true, get: () => value });
  act(() => {
    window.dispatchEvent(new Event(value ? 'online' : 'offline'));
  });
}

afterEach(() => setOnline(true));

describe('MyCheckInPage online only', () => {
  it('disables the buttons and sends nothing while offline, and enables them again when back online', async () => {
    let posts = 0;
    server.use(
      http.get(`${API}/attendance/me/check-in`, () => HttpResponse.json(options)),
      http.post(`${API}/attendance/me/check-ins/web`, () => {
        posts += 1;
        return HttpResponse.json({});
      }),
    );
    await changeLanguage('en');
    renderPage(<MyCheckInPage />);
    const button = await screen.findByRole('button', { name: /Check in/ });
    await waitFor(() => expect(button).toBeEnabled());

    setOnline(false);
    expect(await screen.findByText(/Check-in works online only/)).toBeInTheDocument();
    expect(button).toBeDisabled();
    expect(screen.getByRole('button', { name: /Check out/ })).toBeDisabled();
    expect(posts).toBe(0);

    setOnline(true);
    await waitFor(() => expect(button).toBeEnabled());
    expect(screen.queryByText(/Check-in works online only/)).not.toBeInTheDocument();
  }, 30_000);
});

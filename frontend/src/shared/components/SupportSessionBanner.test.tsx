import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { http as api, parseSupportSession } from '@/shared/api/http';
import { SupportSessionBanner } from './SupportSessionBanner';

beforeEach(async () => {
  await changeLanguage('en');
});

describe('parseSupportSession', () => {
  it('reads the X-Support-Session header', () => {
    expect(parseSupportSession('grant=g1; mode=READ; masked=true; expires=2026-12-15T10:00:00Z; impersonating=u1')).toEqual({
      grant: 'g1',
      mode: 'READ',
      masked: true,
      expires: '2026-12-15T10:00:00Z',
      impersonating: 'u1',
    });
    expect(parseSupportSession(null)).toBeNull();
  });
});

describe('SupportSessionBanner', () => {
  it('shows a persistent banner while an operator views as a user', async () => {
    server.use(
      http.get(`${API}/core/legal-entities`, () =>
        HttpResponse.json([], { headers: { 'X-Support-Session': 'grant=g1; mode=READ; masked=true; impersonating=u-77' } }),
      ),
    );
    renderPage(<SupportSessionBanner />);
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
    await api.get('/core/legal-entities');
    await waitFor(() => expect(screen.getByText('A YourHRM support operator is viewing as user u-77.')).toBeInTheDocument());
    expect(screen.getByText(/Read only · sensitive data masked/)).toBeInTheDocument();
  });
});

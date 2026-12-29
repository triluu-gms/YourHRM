import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { Me } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { meSaas } from '../golive/testSupport';
import type { WhiteLabelSettings } from './api';
import { WhiteLabelPage } from './WhiteLabelPage';
import { ProductBrand } from './ProductBrand';
import './i18n';

const asMe = (me: Me) => http.get(`${API}/core/me`, () => HttpResponse.json(me));

const settings: WhiteLabelSettings = {
  whiteLabel: 'ENABLED',
  customDomain: 'ENABLED',
  defaultHost: 'acme.yourhrm.vn',
  branding: { productName: 'Acme HR', primaryColor: '#1d4ed8', hasLogo: false, version: 1, updatedAt: '2026-12-21T01:00:00Z' },
  senderDomain: {
    domain: 'acme.vn',
    localPart: 'hr',
    fromAddress: 'hr@acme.vn',
    status: 'PENDING',
    records: [
      { type: 'TXT', name: '_yourhrm-verify.acme.vn', value: 'yourhrm-verify=abc', found: true },
      { type: 'TXT', name: 'acme.vn', value: 'v=spf1 include:_spf.yourhrm.vn ~all', found: true },
      { type: 'CNAME', name: 'yhrm1._domainkey.acme.vn', value: 'yhrm1._domainkey.yourhrm.vn', found: false },
    ],
  },
  customDomainSettings: null,
};

beforeEach(async () => {
  server.use(
    asMe(meSaas(P.WHITE_LABEL_VIEW, P.WHITE_LABEL_UPDATE)),
    http.get(`${API}/saas/white-label`, () => HttpResponse.json(settings)),
  );
  await changeLanguage('en');
});

describe('WhiteLabelPage', () => {
  it('shows the DNS records of the sender domain and checks them', async () => {
    let checked = false;
    server.use(
      http.post(`${API}/saas/white-label/sender-domain/check`, () => {
        checked = true;
        return HttpResponse.json({ ...settings, senderDomain: { ...settings.senderDomain!, status: 'VERIFIED' } });
      }),
    );
    const user = userEvent.setup();
    renderPage(<WhiteLabelPage />);
    expect(await screen.findByText('hr@acme.vn')).toBeInTheDocument();
    expect(screen.getByText('Waiting for DNS records')).toBeInTheDocument();
    expect(screen.getByText('yhrm1._domainkey.acme.vn')).toBeInTheDocument();
    expect(screen.getAllByLabelText('Not found')).toHaveLength(1);
    await user.click(screen.getAllByRole('button', { name: 'Check now' })[0]!);
    await waitFor(() => expect(checked).toBe(true));
    expect(await screen.findByText('Verified')).toBeInTheDocument();
  });

  it('adds a custom domain', async () => {
    let sent: unknown = null;
    server.use(
      http.put(`${API}/saas/white-label/custom-domain`, async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json({
          ...settings,
          customDomainSettings: {
            hostname: 'hr.acme.vn',
            status: 'PENDING',
            certStatus: 'NONE',
            url: 'https://hr.acme.vn',
            records: [
              { type: 'TXT', name: '_yourhrm-verify.hr.acme.vn', value: 'yourhrm-verify=x', found: false },
              { type: 'CNAME', name: 'hr.acme.vn', value: 'edge.yourhrm.vn', found: false },
            ],
          },
        });
      }),
    );
    const user = userEvent.setup();
    renderPage(<WhiteLabelPage />);
    expect(await screen.findByText('https://acme.yourhrm.vn')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Host name'), 'hr.acme.vn');
    await user.click(screen.getAllByRole('button', { name: 'Save' }).at(-1)!);
    await waitFor(() => expect(sent).toEqual({ hostname: 'hr.acme.vn' }));
    expect(await screen.findByText('edge.yourhrm.vn')).toBeInTheDocument();
  });

  it('explains an ended add-on and offers no changes', async () => {
    server.use(http.get(`${API}/saas/white-label`, () => HttpResponse.json({ ...settings, whiteLabel: 'READ_ONLY' })));
    renderPage(<WhiteLabelPage />);
    expect(await screen.findAllByText(/The add-on has ended/)).toHaveLength(2);
    expect(screen.queryByRole('button', { name: 'Upload logo' })).not.toBeInTheDocument();
    expect(screen.getByLabelText('Product name')).toBeDisabled();
  });
});

describe('ProductBrand', () => {
  it('shows the product name, YourHRM without branding', async () => {
    server.use(http.get(`${API}/saas/branding`, () => HttpResponse.json({ productName: 'Acme HR' })));
    renderPage(<ProductBrand collapsed={false} fallback="YourHRM" />);
    expect(await screen.findByText('Acme HR')).toBeInTheDocument();
    await waitFor(() => expect(document.title).toBe('Acme HR'));
  });

  it('falls back to YourHRM', async () => {
    server.use(http.get(`${API}/saas/branding`, () => HttpResponse.json({})));
    renderPage(<ProductBrand collapsed={false} fallback="YourHRM" />);
    expect(await screen.findByText('YourHRM')).toBeInTheDocument();
  });
});

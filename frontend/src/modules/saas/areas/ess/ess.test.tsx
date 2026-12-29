import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meFixture } from '@/test/fixtures';
import { reauthenticate, type Me } from '@/shared/auth';
import { changeLanguage } from '@/shared/i18n';
import { BrowserSupportNotice, detectBrowser, isSupportedBrowser } from '@/shared/components';
import { SaasPermissions as P } from '../../permissions';
import type { DsrView, SubjectConsent } from './api';
import { AccountSecurityPage } from './AccountSecurityPage';
import { MyPrivacyPage } from './MyPrivacyPage';
import { LeaverLoginPage } from './LeaverLoginPage';
import { LeaverHomePage } from './LeaverHomePage';
import './i18n';

vi.mock('@/shared/auth', async (importOriginal) => ({
  ...(await importOriginal<Record<string, unknown>>()),
  reauthenticate: vi.fn(),
}));

const ORIGIN = 'http://localhost:3000';
const scope = [{ scopeType: 'SELF' as const, scopeIds: [], includeSubtree: false, fieldMaskLevel: 'NONE' }];

/** `/me` holding exactly these codes (the shared fixture has no SaaS codes). */
const meHolding = (...codes: string[]): Me => ({ ...meFixture, permissions: codes.map((code) => ({ code, scopes: scope })) });
const useMe = (me: Me) => server.use(http.get(`${API}/core/me`, () => HttpResponse.json(me)));

const PERSON = '018f0000-0000-7000-8000-0000000000p1';
const notice = (purposeCode: string, versionNo: number) => ({
  id: `n-${purposeCode}-${versionNo}`,
  purposeCode,
  versionNo,
  titleVi: 'Thông báo xử lý dữ liệu',
  titleEn: 'Data processing notice',
  bodyVi: 'Nội dung tiếng Việt',
  bodyEn: 'We process your religion only for holiday planning.',
  validFrom: '2026-11-01',
  requiresReconsent: false,
  status: 'PUBLISHED',
  publishedAt: '2026-11-01T01:00:00Z',
  version: 1,
});

const consents: SubjectConsent[] = [
  {
    purposeCode: 'hr.religion',
    nameVi: 'Tôn giáo',
    nameEn: 'Religion',
    notice: notice('hr.religion', 2),
    consented: false,
    reconsentRequired: false,
    current: null,
  },
  {
    purposeCode: 'tenant.photo',
    nameVi: 'Ảnh nhân viên',
    nameEn: 'Staff photo',
    notice: notice('tenant.photo', 1),
    consented: true,
    reconsentRequired: false,
    current: {
      id: 'c1',
      subjectType: 'PERSON',
      subjectId: PERSON,
      purposeCode: 'tenant.photo',
      noticeVersion: '1',
      status: 'GIVEN',
      channel: 'ESS',
      givenAt: '2026-11-05T03:00:00Z',
    },
  },
];

const dsr = (id: string, extra: Partial<DsrView['request']> = {}, flags: Partial<DsrView> = {}): DsrView => ({
  request: {
    id,
    subjectType: 'PERSON',
    subjectId: PERSON,
    requestType: 'ACCESS',
    channel: 'ESS',
    receivedAt: '2026-11-20T02:00:00Z',
    dueAt: '2026-12-20T02:00:00Z',
    deadlineDays: 30,
    status: 'COMPLETED',
    exportObjectKey: 't/privacy/dsr/x/export.zip',
    updatedAt: '2026-11-25T02:00:00Z',
    version: 3,
    ...extra,
  },
  overdue: false,
  dueSoon: false,
  handlersFinished: true,
  legalHolds: [],
  ...flags,
});

beforeEach(async () => {
  vi.mocked(reauthenticate).mockClear();
  await changeLanguage('en');
});

afterEach(() => {
  vi.restoreAllMocks();
});

describe('AccountSecurityPage', () => {
  it('hands password and authenticator off to Keycloak, links to the Core profile and logs out everywhere', async () => {
    let bffLoggedOut = false;
    useMe(meHolding(P.PRIVACY_SELF));
    server.use(
      http.post(`${API}/saas/identity/me/logout-everywhere`, () =>
        HttpResponse.json({ userAccountId: meFixture.user.id, sessionsEnded: 3 }),
      ),
      http.post(`${ORIGIN}/bff/logout`, () => {
        bffLoggedOut = true;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    const user = userEvent.setup();
    const { router } = renderPage(<AccountSecurityPage />, { path: '/saas/me/account' });

    expect(await screen.findByText('Signed in as admin')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'My roles and permissions' })).toHaveAttribute('href', '/core/me');
    expect(screen.getByRole('link', { name: 'My privacy' })).toHaveAttribute('href', '/saas/me/privacy');
    expect(screen.getByRole('link', { name: /Change password/ }).getAttribute('href')).toBe(
      '/bff/login?redirect=%2Fsaas%2Fme%2Faccount&kc_action=UPDATE_PASSWORD',
    );
    expect(screen.getByRole('link', { name: /authenticator app/ }).getAttribute('href')).toContain('kc_action=CONFIGURE_TOTP');

    await user.click(screen.getByRole('button', { name: /Log out everywhere/ }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('3 sessions ended')).toBeInTheDocument();
    await waitFor(() => expect(router.state.location.pathname).toBe('/login'));
    expect(bffLoggedOut).toBe(true);
  });

  it('shows my MFA status and sessions and ends another device', async () => {
    let ended: string | undefined;
    const identity = (ids: string[]) => ({
      identityId: 'i1',
      loginMode: 'PASSWORD',
      hasPassword: true,
      mfaEnrolled: true,
      mfaRequired: true,
      sessions: ids.map((id) => ({ id, ipAddress: '10.0.0.' + id.length, started: '2026-12-09T01:00:00Z', lastAccess: '2026-12-09T02:00:00Z', clients: ['yourhrm-web'], current: id === 'here' })),
    });
    useMe(meHolding(P.PRIVACY_SELF));
    server.use(
      http.get(`${API}/saas/identity/me`, () => HttpResponse.json(identity(['here', 'phone']))),
      http.delete(`${API}/saas/identity/me/sessions/:id`, ({ params }) => {
        ended = params.id as string;
        return HttpResponse.json(identity(['here']));
      }),
    );
    const user = userEvent.setup();
    renderPage(<AccountSecurityPage />);
    expect(await screen.findByText('Authenticator app set up')).toBeInTheDocument();
    expect(screen.getByText('Required for you')).toBeInTheDocument();
    expect(await screen.findByText('This device')).toBeInTheDocument();
    // only the other device can be ended from here
    const ends = screen.getAllByRole('button', { name: 'End' });
    expect(ends).toHaveLength(1);
    await user.click(ends[0] as HTMLElement);
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(ended).toBe('phone'));
    await waitFor(() => expect(screen.queryByRole('button', { name: 'End' })).not.toBeInTheDocument());
  });

  it('saves the language on the account and hides the privacy link without the permission', async () => {
    let body: unknown;
    useMe(meHolding());
    server.use(
      http.patch(`${API}/core/me/preferences`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...meHolding(), locale: 'vi-VN' });
      }),
    );
    const user = userEvent.setup();
    renderPage(<AccountSecurityPage />);
    expect(await screen.findByText('Signed in as admin')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'My privacy' })).not.toBeInTheDocument();

    await user.click(screen.getByText('Tiếng Việt'));
    await waitFor(() => expect(body).toEqual({ locale: 'vi-VN' }));
    expect(await screen.findByText('Tài khoản và bảo mật')).toBeInTheDocument();
  });

  it('shows the problem when the identity provider refuses', async () => {
    useMe(meHolding());
    server.use(http.post(`${API}/saas/identity/me/logout-everywhere`, () => problem(422, 'no-identity', 'The session has no identity')));
    const user = userEvent.setup();
    renderPage(<AccountSecurityPage />);
    await user.click(await screen.findByRole('button', { name: /Log out everywhere/ }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findAllByText(/The session has no identity/)).not.toHaveLength(0);
  });
});

describe('LinkedAccountsCard (BR-SAAS-044)', () => {
  const A = '018f0000-0000-7000-8000-00000000000a';
  const B = '018f0000-0000-7000-8000-00000000000b';
  const link = { id: 'l1', homeTenantId: A, homeName: 'Acme', targetTenantId: B, targetName: 'Beta Co', linkedAt: '2026-12-10T02:00:00Z' };

  it('makes a code, links with a code after step-up, switches tenant and unlinks', async () => {
    let linked = false;
    let redeemed: unknown;
    let unlinked = false;
    let calls = 0;
    useMe(meHolding());
    server.use(
      http.post(`${API}/saas/identity/me/links/code`, () =>
        HttpResponse.json({ code: 'ABCDE-FGHJK', expiresAt: '2026-12-16T03:15:00Z' }),
      ),
      http.get(`${API}/saas/identity/me/links`, () => HttpResponse.json(linked ? [link] : [])),
      http.get(`${API}/saas/identity/me/tenants`, () =>
        HttpResponse.json(
          linked
            ? [
                { tenantId: A, slug: 'acme', name: 'Acme', current: true },
                { tenantId: B, slug: 'beta', name: 'Beta Co', current: false },
              ]
            : [{ tenantId: A, slug: 'acme', name: 'Acme', current: true }],
        ),
      ),
      http.post(`${API}/saas/identity/me/links`, async ({ request }) => {
        calls += 1;
        if (calls === 1) return problem(403, 'step-up-required', 'Sign in again');
        redeemed = await request.json();
        linked = true;
        return HttpResponse.json(link, { status: 201 });
      }),
      http.delete(`${API}/saas/identity/me/links/:id`, () => {
        unlinked = true;
        linked = false;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<AccountSecurityPage />);
    expect(await screen.findByText('No linked accounts')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Make a link code' }));
    expect(await screen.findByTestId('link-code')).toHaveTextContent('ABCDE-FGHJK');

    await user.type(screen.getByLabelText('Link code'), 'abcdefghjk');
    await user.click(screen.getByRole('button', { name: 'Link accounts' }));
    // first try: a fresh MFA sign-in is asked for
    await user.click(await screen.findByRole('button', { name: 'Sign in again' }));
    expect(vi.mocked(reauthenticate)).toHaveBeenCalledWith(expect.any(String), { acr: 'step-up' });

    await user.click(screen.getByRole('button', { name: 'Link accounts' }));
    await waitFor(() => expect(redeemed).toEqual({ code: 'abcdefghjk' }));
    expect(await screen.findByText('Linked: you can now switch to Beta Co')).toBeInTheDocument();

    await user.click(await screen.findByRole('button', { name: /Beta Co/ }));
    expect(vi.mocked(reauthenticate)).toHaveBeenLastCalledWith('/', { organization: 'beta' });

    await user.click(screen.getByRole('button', { name: 'Unlink' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(unlinked).toBe(true));
    expect(await screen.findByText('No linked accounts')).toBeInTheDocument();
  });

  it('shows why a code is refused', async () => {
    useMe(meHolding());
    server.use(
      http.get(`${API}/saas/identity/me/links`, () => HttpResponse.json([])),
      http.get(`${API}/saas/identity/me/tenants`, () => HttpResponse.json([])),
      http.post(`${API}/saas/identity/me/links`, () => problem(422, 'invalid-link-code', 'The link code is wrong or expired')),
    );
    const user = userEvent.setup();
    renderPage(<AccountSecurityPage />);
    await user.type(await screen.findByLabelText('Link code'), 'AAAAA-BBBBB');
    await user.click(screen.getByRole('button', { name: 'Link accounts' }));
    expect(await screen.findAllByText(/wrong or expired/)).not.toHaveLength(0);
  });
});

describe('MyPrivacyPage', () => {
  it('shows consents with notice text and version, gives and withdraws consent', async () => {
    let given: unknown;
    let withdrawn = false;
    useMe(meHolding(P.PRIVACY_SELF));
    server.use(
      http.get(`${API}/saas/me/privacy/consents`, () => HttpResponse.json(consents)),
      http.get(`${API}/saas/me/privacy/requests`, () => HttpResponse.json([])),
      http.post(`${API}/saas/me/privacy/consents/hr.religion`, async ({ request }) => {
        given = await request.json();
        return HttpResponse.json({ ...consents[1]!.current, purposeCode: 'hr.religion', noticeVersion: '2' });
      }),
      http.post(`${API}/saas/me/privacy/consents/tenant.photo/withdraw`, () => {
        withdrawn = true;
        return HttpResponse.json({ ...consents[1]!.current, status: 'WITHDRAWN' });
      }),
    );
    const user = userEvent.setup();
    renderPage(<MyPrivacyPage />);

    expect(await screen.findByText('Religion')).toBeInTheDocument();
    expect(screen.getAllByText('Data processing notice')).toHaveLength(2);
    expect(screen.getByText('Notice version 2, in force from 01/11/2026')).toBeInTheDocument();
    expect(screen.getAllByText(/holiday planning/).length).toBeGreaterThan(0);
    expect(screen.getByText(/Consent given on 05\/11\/2026 10:00 \(notice version 1\)/)).toBeInTheDocument();
    expect(screen.getByText('You have not made any request.')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'I agree (version 2)' }));
    await waitFor(() => expect(given).toEqual({ noticeVersion: 2 }));

    await user.click(screen.getByRole('button', { name: 'Withdraw consent' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(withdrawn).toBe(true));
  });

  it('opens a request, shows status and deadline, and downloads a ready export', async () => {
    let opened: unknown;
    const open = vi.spyOn(window, 'open').mockImplementation(() => null);
    useMe(meHolding(P.PRIVACY_SELF));
    server.use(
      http.get(`${API}/saas/me/privacy/consents`, () => HttpResponse.json(consents)),
      http.get(`${API}/saas/me/privacy/requests`, () =>
        HttpResponse.json([
          dsr('r1'),
          dsr('r2', { requestType: 'ERASE', status: 'VERIFYING', exportObjectKey: null }, { overdue: true }),
        ]),
      ),
      http.get(`${API}/saas/me/privacy/requests/r1/export`, () =>
        HttpResponse.json({ url: 'https://storage.test/dsr-r1.zip?sig=1', objectKey: 'k', sha256: 'abc' }),
      ),
      http.post(`${API}/saas/me/privacy/requests`, async ({ request }) => {
        opened = await request.json();
        return HttpResponse.json(dsr('r3', { status: 'VERIFYING', exportObjectKey: null }), { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<MyPrivacyPage />);

    expect(await screen.findByText('A copy of my data')).toBeInTheDocument();
    expect(screen.getByText('Erase my data')).toBeInTheDocument();
    expect(screen.getByText('Awaiting decision')).toBeInTheDocument();
    expect(screen.getByText('Overdue')).toBeInTheDocument();
    expect(screen.getAllByText('Received 20/11/2026 · due 20/12/2026')).toHaveLength(2);

    await user.click(screen.getByRole('button', { name: /Download my data/ }));
    await waitFor(() => expect(open).toHaveBeenCalledWith('https://storage.test/dsr-r1.zip?sig=1', '_blank', 'noopener'));

    await user.click(screen.getByRole('button', { name: /New request/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('combobox'));
    await user.click(await screen.findByTitle('Withdraw a consent'));
    await user.click(within(drawer).getAllByRole('combobox')[1]!);
    await user.click(await screen.findByTitle('Staff photo'));
    await user.click(within(drawer).getByRole('button', { name: 'Send request' }));
    await waitFor(() => expect(opened).toEqual({ requestType: 'WITHDRAW_CONSENT', purposeCode: 'tenant.photo', description: null }));
  });

  it('hides every action without the self-service permission', async () => {
    useMe(meHolding());
    server.use(
      http.get(`${API}/saas/me/privacy/consents`, () => HttpResponse.json(consents)),
      http.get(`${API}/saas/me/privacy/requests`, () => HttpResponse.json([dsr('r1')])),
    );
    renderPage(<MyPrivacyPage />);
    expect(await screen.findByText('Religion')).toBeInTheDocument();
    expect(await screen.findByText('A copy of my data')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /I agree/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Withdraw consent' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New request/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Download my data/ })).not.toBeInTheDocument();
  });
});

describe('LeaverLoginPage', () => {
  it('hands the personal e-mail to Keycloak, which sends the one-time code', async () => {
    const user = userEvent.setup();
    renderPage(<LeaverLoginPage />, { path: '/leaver/login' });
    await user.type(await screen.findByLabelText('Personal e-mail'), 'an@mail.test');
    await user.click(screen.getByRole('button', { name: 'Continue' }));
    await waitFor(() =>
      expect(reauthenticate).toHaveBeenCalledWith('/saas/me/former-employee', { loginHint: 'an@mail.test' }),
    );
  });

  it('refuses an address that is not an e-mail', async () => {
    const user = userEvent.setup();
    renderPage(<LeaverLoginPage />);
    await user.type(await screen.findByLabelText('Personal e-mail'), 'not-an-email');
    await user.click(screen.getByRole('button', { name: 'Continue' }));
    expect(await screen.findByText('This is not a valid e-mail address')).toBeInTheDocument();
    expect(reauthenticate).not.toHaveBeenCalled();
  });
});

describe('LeaverHomePage', () => {
  it('links to the payslip and PIT pages the session may reach', async () => {
    useMe(meHolding('pay.payslip.self', 'pay.pit.self'));
    renderPage(<LeaverHomePage />);
    expect(await screen.findByText('Former employee access')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /My payslips/ })).toHaveAttribute('href', '/payroll/me/payslips');
    expect(screen.getByRole('link', { name: /PIT certificate/ })).toHaveAttribute('href', '/payroll/me/tax');
  });

  it('hides a tile without its permission', async () => {
    useMe(meHolding('pay.payslip.self'));
    renderPage(<LeaverHomePage />);
    expect(await screen.findByRole('link', { name: /My payslips/ })).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: /PIT certificate/ })).not.toBeInTheDocument();
  });
});

describe('BrowserSupportNotice', () => {
  const CHROME = 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Mobile Safari/537.36';
  const EDGE = 'Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0 Safari/537.36 Edg/143.0';
  const SAFARI = 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1';
  const FIREFOX = 'Mozilla/5.0 (X11; Linux x86_64; rv:146.0) Gecko/20100101 Firefox/146.0';
  const IE = 'Mozilla/5.0 (Windows NT 10.0; Trident/7.0; rv:11.0) like Gecko';
  const OLD_CHROME = 'Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/96.0 Safari/537.36';
  const COCCOC = 'Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 (KHTML, like Gecko) coc_coc_browser/120.0 Chrome/120.0 Safari/537.36';

  it('detects the four supported families and rejects others or old versions', () => {
    expect(detectBrowser(EDGE)).toEqual({ name: 'edge', major: 143 });
    expect(detectBrowser(SAFARI)).toEqual({ name: 'safari', major: 18 });
    expect([CHROME, EDGE, SAFARI, FIREFOX].every((ua) => isSupportedBrowser(detectBrowser(ua)))).toBe(true);
    expect([IE, OLD_CHROME, COCCOC].some((ua) => isSupportedBrowser(detectBrowser(ua)))).toBe(false);
  });

  it('shows a dismissible notice only on an unsupported browser', async () => {
    sessionStorage.clear();
    const user = userEvent.setup();
    const { unmount } = renderPage(
      <>
        <span>ready</span>
        <BrowserSupportNotice userAgent={CHROME} />
      </>,
    );
    expect(await screen.findByText('ready')).toBeInTheDocument();
    expect(screen.queryByText(/browser is not supported/)).not.toBeInTheDocument();
    unmount();

    renderPage(<BrowserSupportNotice userAgent={IE} />);
    expect(await screen.findByText(/browser is not supported/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /close/i }));
    await waitFor(() => expect(screen.queryByText(/browser is not supported/)).not.toBeInTheDocument());
    expect(sessionStorage.getItem('yhrm.browserNotice.dismissed')).toBe('1');
  });
});

import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { filterPlatformMenu, PlatformRoles as R, type PlatformMenuEntry } from '../../menu';
import { safeReturnTo } from './shell/PlatformLoginPage';
import { operator, renderConsole, sessionHandler } from './testing';

const consoleInfo = {
  operatorId: 'x',
  roles: [R.PLATFORM_OPS],
  menu: [{ key: 'ops', labelVi: 'Vận hành nền tảng', labelEn: 'Platform operations', path: '/api/v1/platform/ops', roles: [R.PLATFORM_OPS] }],
};

describe('filterPlatformMenu', () => {
  const menu: PlatformMenuEntry[] = [
    { key: 'home', labelKey: 'h', path: '/platform' },
    {
      key: 'g',
      labelKey: 'g',
      roles: [R.COMMERCIAL_ADMIN, R.SUPPORT_AGENT],
      children: [
        { key: 'a', labelKey: 'a', path: '/platform/a', roles: [R.SUPPORT_AGENT] },
        { key: 'b', labelKey: 'b', path: '/platform/b', roles: [R.COMMERCIAL_ADMIN] },
      ],
    },
    { key: 'ops', labelKey: 'o', roles: [R.PLATFORM_OPS], children: [{ key: 'j', labelKey: 'j', path: '/platform/j', roles: [R.PLATFORM_OPS] }] },
  ];

  it('keeps entries of the operator roles and drops empty groups', () => {
    const out = filterPlatformMenu(menu, [R.SUPPORT_AGENT]);
    expect(out.map((e) => e.key)).toEqual(['home', 'g']);
    expect(out[1]?.children?.map((e) => e.key)).toEqual(['a']);
    expect(filterPlatformMenu(menu, []).map((e) => e.key)).toEqual(['home']);
  });

  it('only returns to console paths after sign-in', () => {
    expect(safeReturnTo('/platform/tenants')).toBe('/platform/tenants');
    expect(safeReturnTo('/core/users')).toBe('/platform');
    expect(safeReturnTo('/platform/login')).toBe('/platform');
    expect(safeReturnTo(undefined)).toBe('/platform');
  });
});

describe('operator console shell', () => {
  it('redirects to its own login page without an operator session, then signs in and returns', async () => {
    let session: ReturnType<typeof operator> | { authenticated: false } = { authenticated: false };
    let posted: unknown;
    server.use(
      http.get('http://localhost:3000/bff/platform/session', () =>
        HttpResponse.json(session.authenticated ? session : { authenticated: false, roles: [] }),
      ),
      http.post('http://localhost:3000/bff/platform/login', async ({ request }) => {
        posted = await request.json();
        session = operator([R.PLATFORM_OPS]);
        return HttpResponse.json(session);
      }),
      http.get(`${API}/platform/ops/jobs/summary`, () => HttpResponse.json([])),
      http.get(`${API}/platform/ops/jobs/dead`, () => HttpResponse.json([])),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    const { router } = renderConsole('/platform/ops/jobs');
    expect(await screen.findByText('Back-office sign-in')).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/platform/login');
    await user.type(screen.getByLabelText('Username'), 'op.sre');
    await user.type(screen.getByLabelText('Password'), 'Operator_dev1');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    await waitFor(() => expect(posted).toEqual({ username: 'op.sre', password: 'Operator_dev1' }));
    expect(await screen.findByRole('heading', { name: 'Job queue' })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/platform/ops/jobs');
  });

  it('shows the operator name and roles, a role-filtered menu and the operator band', async () => {
    server.use(sessionHandler(operator([R.PLATFORM_OPS], { name: 'Ops Person' })), http.get(`${API}/platform/console`, () => HttpResponse.json(consoleInfo)));
    await changeLanguage('en');
    renderConsole('/platform');
    expect(await screen.findByTestId('operator-name')).toHaveTextContent('Ops Person');
    expect(screen.getAllByText('Platform operations (SRE)').length).toBeGreaterThan(0);
    expect(screen.getByRole('note')).toHaveTextContent('You are in the operator back-office');
    const menu = screen.getByRole('menu', { name: 'Operator menu' });
    expect(within(menu).getByText('Job queue')).toBeInTheDocument();
    expect(within(menu).queryByText('Provision a tenant')).not.toBeInTheDocument();
    expect(within(menu).getByText('Tenant catalogue')).toBeInTheDocument(); // PLATFORM_OPS reads the catalogue
    // the backend's console sections
    expect(await screen.findByRole('link', { name: 'Platform operations' })).toBeInTheDocument();
  });

  it('sends an operator without the role to the console forbidden page', async () => {
    server.use(sessionHandler(operator([R.SUPPORT_AGENT])));
    await changeLanguage('en');
    const { router } = renderConsole('/platform/ops/jobs');
    expect(await screen.findByText('Not allowed')).toBeInTheDocument();
    expect(screen.getByText(/Platform operations \(SRE\)/)).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/platform/forbidden');
  });

  it('signs out to the console login page', async () => {
    let loggedOut = false;
    server.use(
      http.get('http://localhost:3000/bff/platform/session', () =>
        HttpResponse.json(loggedOut ? { authenticated: false, roles: [] } : operator([R.PLATFORM_OPS])),
      ),
      http.get(`${API}/platform/console`, () => HttpResponse.json(consoleInfo)),
      http.post('http://localhost:3000/bff/platform/logout', () => {
        loggedOut = true;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    const { router } = renderConsole('/platform');
    await user.hover(await screen.findByTestId('operator-name'));
    await user.click(await screen.findByText('Sign out'));
    await waitFor(() => expect(loggedOut).toBe(true));
    await waitFor(() => expect(router.state.location.pathname).toBe('/platform/login'));
  });
});

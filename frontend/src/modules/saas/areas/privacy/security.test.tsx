import { beforeEach, describe, expect, it, vi } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { reauthenticate } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import type { IdentityPolicy, PolicyView } from './api';
import { SecurityPolicyPage, policyViolations } from './SecurityPolicyPage';
import { UserSecurityPage } from './UserSecurityPage';
import { EssActivationPage } from './EssActivationPage';
import { SecurityReportPage } from './SecurityReportPage';
import { meSaas } from './testing';

vi.mock('@/shared/auth', async (importOriginal) => ({
  ...(await importOriginal<Record<string, unknown>>()),
  reauthenticate: vi.fn(),
}));

const ID = `${API}/saas/identity`;
const U1 = '018f0000-0000-7000-8000-00000000b001';

const policy: IdentityPolicy = {
  passwordMinLength: 10,
  passwordMinUpper: 1,
  passwordMinLower: 1,
  passwordMinDigits: 1,
  passwordMinSpecial: 0,
  passwordHistory: 5,
  passwordMaxAgeDays: null,
  passwordBreachedCheck: true,
  lockoutMaxFailures: 5,
  lockoutMinutes: 15,
  mfaExtraRoleCodes: [],
  mfaEssRequired: false,
  mfaEmailOtpAllowed: true,
  sessionIdleMinutes: 30,
  sessionMaxHours: 10,
  sessionMaxConcurrent: null,
  activationLinkHours: 72,
  activationMaxResends: 3,
};
const view = (extra: Partial<PolicyView> = {}): PolicyView => ({ policy, version: 2, defaults: false, syncStatus: 'SYNCED', syncedAt: '2026-12-01T02:00:00Z', syncError: null, privilegedRoles: ['TENANT_OWNER'], ...extra });

const users = { items: [{ id: U1, login: 'nva', displayName: 'Nguyễn Văn A', email: 'a@example.test', status: 'ACTIVE' }], page: 0, size: 20, total: 1 };

beforeEach(async () => {
  await changeLanguage('en');
  server.use(
    http.get(`${API}/core/me`, () => HttpResponse.json(meSaas())),
    http.get(`${API}/core/roles`, () => HttpResponse.json([{ id: 'r1', code: 'TENANT_OWNER', nameVi: 'Chủ tenant', nameEn: 'Tenant owner' }, { id: 'r2', code: 'HR_STAFF', nameVi: 'Nhân sự', nameEn: 'HR staff' }])),
    http.get(`${API}/core/users`, () => HttpResponse.json(users)),
  );
});

describe('policyViolations', () => {
  it('mirrors the backend rules', () => {
    expect(policyViolations(policy)).toEqual({});
    expect(policyViolations({ ...policy, passwordMinLength: 6 })).toHaveProperty('passwordMinLength');
    expect(policyViolations({ ...policy, passwordMinUpper: 5, passwordMinDigits: 6 })).toHaveProperty('complexity');
    expect(policyViolations({ ...policy, sessionIdleMinutes: 700, sessionMaxHours: 10 })).toHaveProperty('sessionIdleMinutes');
  });
});

describe('SecurityPolicyPage', () => {
  it('saves the policy with the version read and shows a failed push', async () => {
    let saved: { url: string; body: unknown } | undefined;
    server.use(
      http.get(`${ID}/policy`, () => HttpResponse.json(view({ syncStatus: 'FAILED', syncError: 'keycloak down' }))),
      http.put(`${ID}/policy`, async ({ request }) => {
        saved = { url: request.url, body: await request.json() };
        return HttpResponse.json(view({ version: 3 }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<SecurityPolicyPage />);
    expect(await screen.findByText('keycloak down')).toBeInTheDocument();
    expect(screen.getByText('Tenant owner')).toBeInTheDocument();
    const length = screen.getByLabelText('Minimum length');
    await waitFor(() => expect(length).toHaveValue('10'));
    await user.clear(length);
    await user.type(length, '12');
    await user.click(screen.getByRole('button', { name: 'Save and push' }));
    await waitFor(() => expect(saved?.url).toContain('version=2'));
    expect(saved?.body).toMatchObject({ passwordMinLength: 12, lockoutMaxFailures: 5 });
    expect(screen.getByRole('button', { name: 'Push again' })).toBeInTheDocument();
  });

  it('is read-only without the update permission', async () => {
    server.use(http.get(`${API}/core/me`, () => HttpResponse.json(meSaas(P.IDENTITY_POLICY_VIEW))), http.get(`${ID}/policy`, () => HttpResponse.json(view())));
    renderPage(<SecurityPolicyPage />);
    expect(await screen.findByText('Version 2')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save and push' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Apply now' })).not.toBeInTheDocument();
    expect(screen.getByLabelText('Minimum length')).toBeDisabled();
  });
});

describe('UserSecurityPage', () => {
  it('forces a logout and sends the user to re-authenticate when the MFA reset needs step-up', async () => {
    let loggedOut = false;
    server.use(
      http.post(`${ID}/users/${U1}/logout`, () => {
        loggedOut = true;
        return HttpResponse.json({ userAccountId: U1, sessionsEnded: 2 });
      }),
      http.post(`${ID}/users/${U1}/mfa/reset`, () => problem(403, 'step-up-required', 'The session is not MFA authenticated')),
    );
    const user = userEvent.setup();
    renderPage(<UserSecurityPage />, { path: '/saas/security/users' });
    expect(await screen.findByText('Nguyễn Văn A')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Log out' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(loggedOut).toBe(true));
    expect(await screen.findByText('2 sessions ended')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Reset MFA' }));
    const confirms = await screen.findAllByRole('button', { name: 'Confirm' });
    await user.click(confirms[confirms.length - 1] as HTMLElement);
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getAllByText('Re-authentication required').length).toBeGreaterThan(0);
    await user.click(within(dialog).getByRole('button', { name: 'Sign in again' }));
    // through the BFF to Keycloak with acr_values=step-up, back to this page
    await waitFor(() => expect(reauthenticate).toHaveBeenCalledWith('/saas/security/users', { acr: 'step-up' }));
  });

  it('hides the MFA reset and tenant logout without their permissions', async () => {
    server.use(http.get(`${API}/core/me`, () => HttpResponse.json(meSaas(P.USER_SESSION_REVOKE))));
    renderPage(<UserSecurityPage />);
    expect(await screen.findByText('Nguyễn Văn A')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Log out' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Reset MFA' })).not.toBeInTheDocument();
  });
});

describe('EssActivationPage', () => {
  it('activates the selected users and reports the batch, listing the employees without e-mail', async () => {
    let body: unknown;
    server.use(
      http.post(`${ID}/ess-activations`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({
          batchId: 'b1',
          counts: { SENT: 1 },
          items: [{ userAccountId: U1, login: 'nva', displayName: 'Nguyễn Văn A', status: 'SENT', reason: null, expiresAt: '2026-12-12T02:00:00Z', sentCount: 1 }],
        });
      }),
      http.get(`${ID}/ess-activations/without-email`, () =>
        HttpResponse.json([{ userAccountId: 'u2', login: 'ttb', displayName: 'Trần Thị B', status: 'SKIPPED_NO_EMAIL', reason: 'NO_EMAIL', sentCount: 0 }]),
      ),
    );
    const user = userEvent.setup();
    renderPage(<EssActivationPage />);
    expect(await screen.findByText('Nguyễn Văn A')).toBeInTheDocument();
    const row = screen.getByText('Nguyễn Văn A').closest('tr') as HTMLElement;
    await user.click(within(row).getByRole('checkbox'));
    await user.click(screen.getByRole('button', { name: 'Send activation (1)' }));
    await waitFor(() => expect(body).toEqual({ userAccountIds: [U1] }));
    expect(await screen.findByText('Sent: 1')).toBeInTheDocument();

    await user.click(screen.getByRole('tab', { name: 'Without e-mail' }));
    expect(await screen.findByText('Trần Thị B')).toBeInTheDocument();
    expect(screen.getByText(/receive printed payslips \(R3-05\)/)).toBeInTheDocument();
  });

  it('offers only the status lists without the execute permission', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meSaas(P.ESS_ACTIVATION_VIEW))),
      http.get(`${ID}/ess-activations`, () => HttpResponse.json([{ userAccountId: U1, login: 'nva', displayName: 'Nguyễn Văn A', status: 'SENT', sentCount: 1 }])),
    );
    renderPage(<EssActivationPage />);
    expect(await screen.findByText('Nguyễn Văn A')).toBeInTheDocument();
    expect(screen.queryByRole('tab', { name: 'Send activations' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Resend' })).not.toBeInTheDocument();
  });
});

describe('SecurityReportPage', () => {
  const report = {
    from: '2026-11-09T00:00:00Z',
    to: '2026-12-09T00:00:00Z',
    counts: { LOGIN: 120, LOGIN_ERROR: 7, LOCKOUT: 1 },
    lockedUsers: 1,
    activeUsers: 40,
    mfaRequired: 5,
    mfaEnrolled: 4,
    mfaMissing: 1,
    events: [{ at: '2026-12-08T02:00:00Z', type: 'LOGIN_ERROR', userAccountId: U1, login: 'nva', error: 'invalid_user_credentials', ipAddress: '10.0.0.1' }],
    actions: [{ at: '2026-12-08T03:00:00Z', action: 'MFA_RESET', targetUserAccountId: U1, actorUserAccountId: U1, outcome: 'DONE', detail: null }],
  };

  it('shows the figures and events and exports CSV', async () => {
    let csv = false;
    URL.createObjectURL = () => 'blob:x';
    URL.revokeObjectURL = () => {};
    server.use(
      http.get(`${ID}/security-report`, () => HttpResponse.json(report)),
      http.get(`${ID}/security-report.csv`, () => {
        csv = true;
        return new HttpResponse('a,b', { headers: { 'Content-Type': 'text/csv' } });
      }),
      http.get(`${API}/core/users/${U1}`, () => HttpResponse.json(users.items[0])),
    );
    const user = userEvent.setup();
    renderPage(<SecurityReportPage />);
    expect(await screen.findByText('invalid_user_credentials')).toBeInTheDocument();
    expect(screen.getByText('Failed sign-in: 7')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Export CSV/ }));
    await waitFor(() => expect(csv).toBe(true));
  });

  it('hides the export without the permission', async () => {
    server.use(http.get(`${API}/core/me`, () => HttpResponse.json(meSaas(P.SECURITY_REPORT_VIEW))), http.get(`${ID}/security-report`, () => HttpResponse.json(report)));
    renderPage(<SecurityReportPage />);
    expect(await screen.findByText('invalid_user_credentials')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Export CSV/ })).not.toBeInTheDocument();
  });
});

import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { PlatformRoles as R } from '../../menu';
import { operator, renderConsole, sessionHandler } from '../console/testing';
import type { FlagView } from './api';

const T1 = '018f0000-0000-7000-8000-0000000001a1';

const flag = (over: Partial<FlagView> = {}): FlagView => ({
  key: 'pay.new_ot_rule',
  module: 'pay',
  descriptionVi: 'Quy tắc OT mới',
  descriptionEn: 'New OT rule',
  enabledGlobally: false,
  rings: ['PILOT'],
  plans: [],
  effectiveFrom: null,
  optIn: true,
  rolloutPercent: 25,
  killed: false,
  killReason: null,
  source: 'DATABASE',
  status: 'ACTIVE',
  version: 3,
  targets: [],
  ...over,
});

describe('FeatureFlagsPage', () => {
  it('shows an override of the configured default, goes back to it with a reason and flags rules nobody matches', async () => {
    let reset: string | undefined;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/ops/flags`, () =>
        HttpResponse.json([
          flag({
            overridesConfig: true,
            targets: [{ tenantId: T1, flagKey: 'pay.new_ot_rule', target: { enabled: true, userGroups: ['OLD_ROLE'], reason: 'beta' }, updatedAt: '2026-12-01T00:00:00Z' }],
            unmatchedGroups: { [T1]: ['OLD_ROLE'] },
          }),
        ]),
      ),
      http.delete(`${API}/platform/ops/flags/pay.new_ot_rule`, ({ request }) => {
        reset = new URL(request.url).searchParams.get('reason') ?? undefined;
        return HttpResponse.json(flag({ source: 'CONFIG', version: null }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/ops/flags');
    expect(await screen.findByText('Overrides the configured default')).toBeInTheDocument();
    expect(screen.getByText('1 rule matches no one')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Back to configuration' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Reason'), 'release plan');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(reset).toBe('release plan'));
  });

  it('lists flags with their scopes and pulls the kill-switch with a reason', async () => {
    let killBody: unknown;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/ops/flags`, () => HttpResponse.json([flag()])),
      http.post(`${API}/platform/ops/flags/pay.new_ot_rule/kill-switch`, async ({ request }) => {
        killBody = await request.json();
        return HttpResponse.json(flag({ killed: true, killReason: 'incident' }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/ops/flags');
    expect(await screen.findByText('New OT rule')).toBeInTheDocument();
    expect(screen.getByText('25% of tenants')).toBeInTheDocument();
    expect(screen.getByText('Pilot')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Kill' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Reason'), 'P1 incident');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(killBody).toEqual({ killed: true, reason: 'P1 incident' }));
  });

  it('creates a flag and sets a user-group rule for a tenant', async () => {
    let saved: Record<string, unknown> | undefined;
    let rule: unknown;
    server.use(
      sessionHandler(operator([R.PLATFORM_OPS])),
      http.get(`${API}/platform/ops/flags`, () => HttpResponse.json([flag()])),
      http.get(`${API}/platform/tenants`, () => HttpResponse.json([{ id: T1, slug: 'acme', name: 'Acme', state: 'ACTIVE', modules: [], legalEntities: 1 }])),
      http.put(`${API}/platform/ops/flags`, async ({ request }) => {
        saved = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(flag({ key: String(saved.key) }));
      }),
      http.put(`${API}/platform/ops/flags/pay.new_ot_rule/tenants/${T1}`, async ({ request }) => {
        rule = await request.json();
        return HttpResponse.json({});
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderConsole('/platform/ops/flags');
    await user.click(await screen.findByRole('button', { name: 'New flag' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Key'), 'core.beta_screen');
    await user.type(within(modal).getByLabelText('Description (Vietnamese)'), 'Màn hình beta');
    await user.type(within(modal).getByLabelText('Description (English)'), 'Beta screen');
    await user.type(within(modal).getByLabelText('Reason'), 'canary');
    await user.click(within(modal).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(saved).toMatchObject({ key: 'core.beta_screen', module: 'pay', reason: 'canary', version: null, status: 'ACTIVE' }));

    await user.click(screen.getByRole('button', { name: 'Tenant rule' }));
    const ruleModal = (await screen.findByText('Tenant rule for pay.new_ot_rule')).closest('.ant-modal-content') as HTMLElement;
    await user.click(within(ruleModal).getByLabelText('Tenant'));
    await user.click(await screen.findByTitle('Acme (acme)'));
    const groups = within(ruleModal).getByLabelText('Only for user groups (role codes)');
    await user.type(groups, 'HR_PILOT{enter}');
    await user.type(within(ruleModal).getByLabelText('Reason'), 'beta');
    await user.click(within(ruleModal).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(rule).toEqual({ enabled: true, userGroups: ['HR_PILOT'], reason: 'beta' }));
  });
});

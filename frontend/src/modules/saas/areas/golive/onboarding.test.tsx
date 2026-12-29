import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { SaasPermissions as P } from '../../permissions';
import { meSaas } from './testSupport';
import { ONBOARDING_STEPS, type OnboardingProgress, type OnboardingStep } from './onboardingApi';
import { OnboardingPage } from './OnboardingPage';
import './i18n';

const PATHS: Record<string, string> = { COMPANY: '/core/legal-entities', WORK_SCHEDULE: '/attendance/schedule-patterns' };

function progress(over: Partial<Record<string, Partial<OnboardingStep>>> = {}): OnboardingProgress {
  const steps = ONBOARDING_STEPS.map((code, i) => ({
    code,
    stepNo: i + 1,
    status: 'TODO' as const,
    count: 0,
    needed: code === 'USER_INVITES' ? 2 : 1,
    signalAvailable: !['WORK_SCHEDULE', 'LEAVE_POLICY'].includes(code),
    percent: 0,
    path: PATHS[code] ?? '/x',
    ...over[code],
  }));
  const done = steps.filter((s) => s.status !== 'TODO').length;
  return { steps, done, total: 8, percent: Math.floor((done * 100) / 8), nextStep: steps.find((s) => s.status === 'TODO')?.code ?? null };
}

beforeEach(async () => {
  await changeLanguage('en');
});

describe('OnboardingPage (BR-SAAS-074)', () => {
  it('shows progress and next step, links each step, marks done and skips with a reason', async () => {
    let state = progress({ COMPANY: { status: 'DONE', count: 1, percent: 100 } });
    const calls: string[] = [];
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meSaas(P.GOLIVE_VIEW, P.GOLIVE_UPDATE))),
      http.get(`${API}/saas/onboarding`, () => HttpResponse.json(state)),
      http.post(`${API}/saas/onboarding/steps/:code/done`, ({ params }) => {
        calls.push(`done:${params.code as string}`);
        state = progress({ COMPANY: { status: 'DONE' }, ORG_STRUCTURE: { status: 'MANUAL_DONE' } });
        return HttpResponse.json(state);
      }),
      http.post(`${API}/saas/onboarding/steps/:code/skip`, async ({ params, request }) => {
        calls.push(`skip:${params.code as string}:${((await request.json()) as { note: string }).note}`);
        state = progress({ COMPANY: { status: 'DONE' }, ORG_STRUCTURE: { status: 'MANUAL_DONE' }, WORK_SCHEDULE: { status: 'SKIPPED', note: 'No shifts' } });
        return HttpResponse.json(state);
      }),
    );
    const user = userEvent.setup();
    renderPage(<OnboardingPage />, { path: '/saas/onboarding' });
    expect(await screen.findByText('1 of 8 steps done')).toBeInTheDocument();
    expect(screen.getByText('Next: Organisation structure')).toBeInTheDocument();
    const company = screen.getByTestId('step-COMPANY');
    expect(within(company).getByRole('link', { name: 'Open' })).toHaveAttribute('href', '/core/legal-entities');
    expect(within(company).queryByRole('button', { name: 'Mark as done' })).not.toBeInTheDocument();
    expect(within(screen.getByTestId('step-WORK_SCHEDULE')).getByText(/does not report its set-up/)).toBeInTheDocument();

    await user.click(within(screen.getByTestId('step-ORG_STRUCTURE')).getByRole('button', { name: 'Mark as done' }));
    expect(await screen.findByText('2 of 8 steps done')).toBeInTheDocument();

    await user.click(within(screen.getByTestId('step-WORK_SCHEDULE')).getByRole('button', { name: 'Skip' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByRole('button', { name: 'Skip' })).toBeDisabled();
    await user.type(within(dialog).getByLabelText('Why is this step skipped?'), 'No shifts');
    await user.click(within(dialog).getByRole('button', { name: 'Skip' }));
    await waitFor(() => expect(calls).toEqual(['done:ORG_STRUCTURE', 'skip:WORK_SCHEDULE:No shifts']));
    expect(await within(screen.getByTestId('step-WORK_SCHEDULE')).findByText('No shifts')).toBeInTheDocument();
    expect(within(screen.getByTestId('step-WORK_SCHEDULE')).getByRole('button', { name: 'Reopen' })).toBeInTheDocument();
  });

  it('is read-only without the update permission', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meSaas(P.GOLIVE_VIEW))),
      http.get(`${API}/saas/onboarding`, () => HttpResponse.json(progress())),
    );
    renderPage(<OnboardingPage />, { path: '/saas/onboarding' });
    expect(await screen.findByText('0 of 8 steps done')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Mark as done' })).not.toBeInTheDocument();
  });
});

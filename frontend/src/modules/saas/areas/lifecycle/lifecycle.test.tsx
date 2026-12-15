import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { SaasPermissions as P } from '../../permissions';
import { meSaas } from '../privacy/testing';
import type { LegalHold, Offboarding, RetentionRunView, TenantExport } from './api';
import { OffboardingPage } from './OffboardingPage';
import { LegalHoldsPage } from './LegalHoldsPage';
import { RetentionRunsPage } from './RetentionRunsPage';

const T = '018f0000-0000-7000-8000-0000000000t1';
const EXP = '018f0000-0000-7000-8000-00000000e001';

beforeEach(async () => {
  await changeLanguage('en');
  server.use(http.get(`${API}/core/me`, () => HttpResponse.json(meSaas())));
});

const ready: TenantExport = {
  id: EXP,
  tenantId: T,
  triggerType: 'CONTRACT_END',
  status: 'READY',
  requestedAt: '2026-12-01T02:00:00Z',
  dueAt: '2026-12-04T02:00:00Z',
  completedAt: '2026-12-01T03:00:00Z',
  attempts: 1,
  formatVersion: 'yhrm-tenant-export/1',
  fileName: 'acme-export.tar.gz.enc',
  sha256: 'ab'.repeat(32),
  sizeBytes: 1024,
  tableCount: 120,
  rowCount: 5400,
  documentCount: 7,
  expiresAt: '2026-12-31T03:00:00Z',
  downloadCount: 0,
  hasPassphrase: true,
};

const overview = (owner: boolean): Offboarding => ({
  state: 'TERMINATING',
  purgeDueAt: '2027-03-01T00:00:00Z',
  purgedAt: null,
  owner,
  exports: [ready],
});

describe('OffboardingPage', () => {
  it('lets the owner download the archive and read the passphrase separately', async () => {
    let opened = '';
    window.open = ((url: string) => {
      opened = url;
      return null;
    }) as typeof window.open;
    server.use(
      http.get(`${API}/saas/offboarding`, () => HttpResponse.json(overview(true))),
      http.get(`${API}/saas/offboarding/exports/${EXP}/link`, () =>
        HttpResponse.json({ url: 'https://files.test/signed', fileName: ready.fileName, linkExpiresAt: '2026-12-15T10:05:00Z', decryptCommand: 'openssl enc -d …' }),
      ),
      http.get(`${API}/saas/offboarding/exports/${EXP}/passphrase`, () =>
        HttpResponse.json({ exportId: EXP, passphrase: 'correct-horse-battery', decryptCommand: 'openssl enc -d -aes-256-cbc -pbkdf2' }),
      ),
    );
    const user = userEvent.setup();
    renderPage(<OffboardingPage />);
    expect(await screen.findByText('Terminating (retention period)')).toBeInTheDocument();
    expect(screen.getByText('Contract end')).toBeInTheDocument();
    expect(screen.getByText('120 tables, 5.400 rows, 7 documents')).toBeInTheDocument();
    // D-dev2-09: the checklist states the tenant's own retention duty, the download window and the deletion date
    const checklist = screen.getByTestId('offboarding-checklist');
    expect(checklist).toHaveTextContent('responsible for keeping its records');
    expect(checklist).toHaveTextContent('downloaded for 30 days');
    expect(checklist).toHaveTextContent('deleted permanently from 01/03/2027');
    await user.click(screen.getByRole('button', { name: 'Download' }));
    await waitFor(() => expect(opened).toBe('https://files.test/signed'));
    await user.click(screen.getByRole('button', { name: 'Show passphrase' }));
    expect(await screen.findByText('correct-horse-battery')).toBeInTheDocument();
  });

  it('asks for a fresh MFA sign-in before showing the passphrase', async () => {
    server.use(
      http.get(`${API}/saas/offboarding`, () => HttpResponse.json(overview(true))),
      http.get(`${API}/saas/offboarding/exports/${EXP}/passphrase`, () =>
        problem(403, 'step-up-required', 'The session is not MFA authenticated'),
      ),
    );
    const user = userEvent.setup();
    renderPage(<OffboardingPage />);
    await user.click(await screen.findByRole('button', { name: 'Show passphrase' }));
    expect(await screen.findByText('Sign in again')).toBeInTheDocument();
    expect(screen.queryByTestId('export-passphrase')).not.toBeInTheDocument();
  });

  it('requests a new export as the owner', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/saas/offboarding`, () => HttpResponse.json({ ...overview(true), state: 'ACTIVE', purgeDueAt: null, exports: [] })),
      http.post(`${API}/saas/offboarding/exports`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...ready, status: 'REQUESTED', triggerType: 'OWNER_REQUEST' }, { status: 202 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<OffboardingPage />);
    await user.click(await screen.findByRole('button', { name: 'Request full export' }));
    const dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByLabelText('Reason (optional)'), 'Switching provider');
    await user.click(within(dialog).getByRole('button', { name: 'Request full export' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Switching provider' }));
  });

  it('shows the status but no download to someone who is not the owner', async () => {
    server.use(http.get(`${API}/saas/offboarding`, () => HttpResponse.json(overview(false))));
    renderPage(<OffboardingPage />);
    expect(await screen.findByText(/Only the Tenant Owner can request/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Download' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Request full export' })).not.toBeInTheDocument();
  });
});

const hold = (extra: Partial<LegalHold> = {}): LegalHold => ({
  id: '018f0000-0000-7000-8000-00000000h001',
  tenantId: T,
  scope: 'CATEGORY',
  dataCategory: 'PAYROLL_RESULT',
  reason: 'Tax inspection 2026',
  reference: 'QD-12/2026',
  placedByType: 'USER',
  placedBy: null,
  placedAt: '2026-12-10T02:00:00Z',
  ...extra,
});

describe('LegalHoldsPage', () => {
  it('lists holds, places one on a data category and releases one with a reason', async () => {
    let placed: unknown;
    let released: unknown;
    server.use(
      http.get(`${API}/saas/privacy/legal-holds`, () =>
        HttpResponse.json([hold(), hold({ id: '018f0000-0000-7000-8000-00000000h002', scope: 'TENANT', dataCategory: null, placedByType: 'OPERATOR', reason: 'Court order' })]),
      ),
      http.get(`${API}/saas/privacy/retention-policies`, () =>
        HttpResponse.json([{ dataCategory: 'PAYROLL_RESULT', retentionPeriod: 'P10Y', legalFloor: 'P10Y', anchorEvent: 'RECORD_DATE', action: 'ARCHIVE', global: true }]),
      ),
      http.post(`${API}/saas/privacy/legal-holds`, async ({ request }) => {
        placed = await request.json();
        return HttpResponse.json(hold(), { status: 201 });
      }),
      http.post(`${API}/saas/privacy/legal-holds/:id/release`, async ({ request }) => {
        released = await request.json();
        return HttpResponse.json(hold({ releasedAt: '2026-12-15T02:00:00Z', releaseReason: 'done' }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<LegalHoldsPage />);
    expect(await screen.findByText('Tax inspection 2026')).toBeInTheDocument();
    expect(screen.getByText('Whole tenant (vendor)')).toBeInTheDocument();
    // the vendor's tenant-wide hold cannot be released by the tenant
    expect(screen.getAllByRole('button', { name: 'Release' })).toHaveLength(1);

    await user.click(screen.getByRole('button', { name: 'Place hold' }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText('Data category'));
    await user.click(await screen.findByTitle('Payroll results'));
    await user.type(within(drawer).getByLabelText('Reason'), 'Audit');
    await user.click(within(drawer).getAllByRole('button', { name: 'Place hold' }).at(-1)!);
    await waitFor(() => expect(placed).toEqual({ scope: 'CATEGORY', dataCategory: 'PAYROLL_RESULT', subjectType: null, subjectId: null, reason: 'Audit', reference: null }));

    await user.click(screen.getByRole('button', { name: 'Release' }));
    const modal = await screen.findByRole('dialog', { name: 'Release the hold' });
    await user.type(within(modal).getByLabelText('Reason for release'), 'Inspection closed');
    await user.click(within(modal).getByRole('button', { name: 'Release' }));
    await waitFor(() => expect(released).toEqual({ reason: 'Inspection closed' }));
  });

  it('hides the actions without the hold permission', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meSaas(P.PRIVACY_VIEW))),
      http.get(`${API}/saas/privacy/legal-holds`, () => HttpResponse.json([hold()])),
    );
    renderPage(<LegalHoldsPage />);
    expect(await screen.findByText('Tax inspection 2026')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Place hold' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Release' })).not.toBeInTheDocument();
  });
});

const runView: RetentionRunView = {
  run: { id: 'r1', dryRun: true, triggerType: 'MANUAL', asOf: '2026-12-15', status: 'COMPLETED', startedAt: '2026-12-15T02:00:00Z', finishedAt: '2026-12-15T02:00:01Z', eligible: 3, applied: 0, held: 1 },
  items: [
    { id: 'i1', dataCategory: 'HR_LABOUR_RECORD', module: null, action: 'ANONYMISE', anchorEvent: 'EMPLOYMENT_END', retentionPeriod: 'P10Y', cutoff: '2016-12-15', outcome: 'NO_HANDLER', eligible: 0, applied: 0, held: 0, detail: null },
    { id: 'i2', dataCategory: 'PRIVACY_DSR_RECORD', module: 'saas', action: 'ANONYMISE', anchorEvent: 'RECORD_DATE', retentionPeriod: 'P3Y', cutoff: '2023-12-15', outcome: 'DRY_RUN', eligible: 3, applied: 0, held: 1, detail: null },
  ],
};

describe('RetentionRunsPage', () => {
  it('starts a dry run and shows the counts per category', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/saas/privacy/retention-runs`, () => HttpResponse.json(body ? [runView.run] : [])),
      http.get(`${API}/saas/privacy/retention-runs/r1`, () => HttpResponse.json(runView)),
      http.post(`${API}/saas/privacy/retention-runs`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(runView);
      }),
    );
    const user = userEvent.setup();
    renderPage(<RetentionRunsPage />);
    await user.click(await screen.findByRole('button', { name: 'Dry run' }));
    await waitFor(() => expect(body).toEqual({ dryRun: true }));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByText('No module applies it')).toBeInTheDocument();
    expect(within(drawer).getByText('Labour record')).toBeInTheDocument();
  });

  it('explains when applying is not enabled', async () => {
    server.use(
      http.get(`${API}/saas/privacy/retention-runs`, () => HttpResponse.json([])),
      http.post(`${API}/saas/privacy/retention-runs`, () => problem(409, 'retention-apply-disabled')),
    );
    const user = userEvent.setup();
    renderPage(<RetentionRunsPage />);
    await user.click(await screen.findByRole('button', { name: 'Apply' }));
    await user.click(await screen.findByRole('button', { name: /OK|Confirm|Yes/ }));
    expect(await screen.findByText('Applying the retention job is not enabled yet; run a dry run.')).toBeInTheDocument();
  });
});

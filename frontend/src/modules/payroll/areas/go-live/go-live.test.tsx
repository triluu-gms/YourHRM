import { describe, expect, it } from 'vitest';
import dayjs from 'dayjs';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { OpeningReport, RetentionPolicy, Verification } from './api';
import { OpeningBalancesPage } from './OpeningBalancesPage';
import { GoldenPackPage, parseDraft } from './GoldenPackPage';
import { RetentionPage } from './RetentionPage';

const LE = '018f0000-0000-7000-8000-0000000009a1';
const E1 = '018f0000-0000-7000-8000-0000000009c1';

const lookups = [http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { legalNameVi: 'Công ty A', shortName: 'Cty A' } }]))];

const report = (extra: Partial<OpeningReport> = {}): OpeningReport => ({
  legalEntityId: LE,
  taxYear: 2026,
  goLiveMonth: dayjs().startOf('month').format('YYYY-MM-DD'),
  lockedSince: null,
  totals: [
    { month: '2026-01-01', source: 'YTD', code: 'GROSS', amount: 125000000 },
    { month: '2026-01-01', source: 'SI', code: 'SI_EE', amount: 8000000 },
  ],
  employees: [{ employmentId: E1, employeeNo: 'NV001', fullName: 'Nguyễn Văn A', issues: ['MISSING_MONTH:2026-02-01', 'SI_MISMATCH:2026-01-01:HI'] }],
  issueCount: 2,
  totalsSha256: 'abcdef0123456789abcdef',
  signoff: null,
  ...extra,
});

describe('OpeningBalancesPage', () => {
  it('shows the totals and differences and signs off accepting the differences with a note', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/opening-balances/report`, () => HttpResponse.json(report())),
      http.post(`${API}/payroll/opening-balances/sign-off`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(
          report({ signoff: { id: 's1', totalsSha256: 'abcdef0123456789abcdef', issueCount: 2, note: 'ok', signedAt: '2026-12-05T03:00:00Z' } }),
        );
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<OpeningBalancesPage />);
    expect(await screen.findByText('Nguyễn Văn A')).toBeInTheDocument();
    expect(screen.getByText('No year-to-date row for 02/2026')).toBeInTheDocument();
    expect(screen.getByText('HI of 01/2026 differs from the SI history')).toBeInTheDocument();
    expect(screen.getByText('The opening balances are not signed off yet.')).toBeInTheDocument();
    expect(screen.getByText('GROSS')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Sign off/ }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('button', { name: 'Sign off' }));
    expect(await within(modal).findByText(/Accept the open differences/)).toBeInTheDocument();
    await user.click(within(modal).getByRole('checkbox'));
    await user.type(within(modal).getByLabelText('Note'), 'Agreed with C&B');
    await user.click(within(modal).getByRole('button', { name: 'Sign off' }));
    await waitFor(() => expect(body).toMatchObject({ legalEntityId: LE, acceptDifferences: true, note: 'Agreed with C&B' }));
    expect(await screen.findByText(/Signed off on .* with 2 accepted differences/)).toBeInTheDocument();
  });

  it('asks to sign again when the totals changed, and hides sign-off without the permission', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.OPENING_LOAD))),
      http.get(`${API}/payroll/opening-balances/report`, () =>
        HttpResponse.json(report({ signoff: { id: 's1', totalsSha256: 'old', issueCount: 0, signedAt: '2026-12-01T03:00:00Z' } })),
      ),
    );
    await changeLanguage('en');
    renderPage(<OpeningBalancesPage />);
    expect(await screen.findByText(/The totals changed after the sign-off/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Sign off/ })).not.toBeInTheDocument();
  });

  it('shows the comparison mapping and flags unknown targets', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/payroll/opening-balances/report`, () => HttpResponse.json(report({ totals: [], employees: [], issueCount: 0 }))),
      http.get(`${API}/payroll/opening-balances/comparison-elements`, () =>
        HttpResponse.json({ legalEntityId: LE, elements: ['BASE_SALARY', 'TOTAL.NET'], mapping: { LUONG_CB: 'BASE_SALARY', THUC_LINH: 'NET' }, unknownTargets: ['NET'] }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<OpeningBalancesPage />);
    expect(await screen.findByText('Nothing is loaded for this legal entity before the go-live month.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Sign off/ })).toBeDisabled();
    await user.click(screen.getByRole('tab', { name: 'Comparison mapping' }));
    expect(await screen.findByText('LUONG_CB')).toBeInTheDocument();
    expect(screen.getByText('Mapped to elements that do not exist: NET')).toBeInTheDocument();
    expect(screen.getByText('Unknown')).toBeInTheDocument();
  });
});

const verification = (extra: Partial<Verification> = {}): Verification => ({
  id: 'v1',
  legalPackVersion: 7,
  goldenPackVersion: 'GP-2026.4',
  kernelVersion: 'K-1.9',
  blocking: false,
  deterministic: true,
  counts: { PASS: 118, AFFECTED: 2 },
  findings: [
    { scenarioId: 'PIT-012', area: 'PIT', title: 'Family deduction raised', verdict: 'AFFECTED', blocking: false, error: null, differences: ['PIT: 1200000 -> 950000'], legalChanged: ['PIT.FAMILY_DEDUCTION.SELF@2027-01-01'] },
  ],
  reportSha256: '0123456789abcdef0123',
  report: 'golden report',
  verifiedAt: '2026-12-05T02:00:00Z',
  signoff: null,
  current: true,
  ...extra,
});

describe('GoldenPackPage', () => {
  it('parses draft values', () => {
    expect(parseDraft('{"A": [{"from": "2027-01-01", "value": 1}]}')).toEqual({ A: [{ from: '2027-01-01', value: 1 }] });
    expect(parseDraft('{"A": [{"from": null, "value": "x"}]}')).not.toBeNull();
    expect(parseDraft('{}')).toBeNull();
    expect(parseDraft('{"A": 1}')).toBeNull();
    expect(parseDraft('{"A": [{"from": "01/01/2027", "value": 1}]}')).toBeNull();
    expect(parseDraft('nope')).toBeNull();
  });

  it('opens the latest verification and signs it off, requiring a note when scenarios are affected', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/payroll/golden-pack/verifications/7`, () => HttpResponse.json(verification())),
      http.post(`${API}/payroll/golden-pack/verifications/7/sign-off`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(verification({ signoff: { decision: 'APPROVED', consultant: 'Trần B', note: 'reviewed', signedAt: '2026-12-05T04:00:00Z' } }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<GoldenPackPage />);
    await user.type(await screen.findByLabelText('Legal pack version'), '7');
    await user.click(screen.getByRole('button', { name: 'Open' }));
    expect(await screen.findByText('PIT-012')).toBeInTheDocument();
    expect(screen.getByText('Not blocking, waiting for a consultant\'s sign-off.')).toBeInTheDocument();
    expect(screen.getByText('Affected by draft: 2')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Sign off/ }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Consultant'), 'Trần B');
    await user.click(within(modal).getByRole('button', { name: 'Sign off' }));
    expect(await within(modal).findByText(/explain why it is approved/)).toBeInTheDocument();
    await user.type(within(modal).getByLabelText('Note'), 'reviewed');
    await user.click(within(modal).getByRole('button', { name: 'Sign off' }));
    await waitFor(() => expect(body).toEqual({ decision: 'APPROVED', consultant: 'Trần B', note: 'reviewed' }));
    expect(await screen.findByText(/Publishable/)).toBeInTheDocument();
  });

  it('says when a version was never verified and runs a verification of draft values', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/payroll/golden-pack/verifications/9`, () => problem(404, 'not-found')),
      http.post(`${API}/payroll/golden-pack/verifications`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(verification({ legalPackVersion: 9, blocking: true, counts: { FAIL: 1 }, findings: [{ scenarioId: 'SI-001', verdict: 'FAIL', blocking: true, differences: [], legalChanged: [] }] }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<GoldenPackPage />);
    await user.type(await screen.findByLabelText('Legal pack version'), '9');
    await user.click(screen.getByRole('button', { name: 'Open' }));
    expect(await screen.findByText('Legal pack version 9 has not been verified yet.')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Run verification/ }));
    const drawer = await screen.findByRole('dialog');
    const values = within(drawer).getByLabelText('Draft values (JSON)');
    await user.click(values);
    await user.paste('{"SI.BASE": [{"from": "2027-01-01", "value": 2530000}]}');
    await user.click(within(drawer).getByRole('button', { name: /Run verification/ }));
    await waitFor(() => expect(body).toEqual({ legalPackVersion: 9, values: { 'SI.BASE': [{ from: '2027-01-01', value: 2530000 }] } }));
    expect(await screen.findByText(/Blocking: some scenarios fail/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Sign off/ })).toBeInTheDocument();
  });
});

const policies: RetentionPolicy[] = [
  { category: 'PAYROLL_RESULT', paramKey: 'RETENTION.PAYROLL_RECORD_YEARS', years: 10, resolved: true, anchor: 'RECORD_DATE', action: 'ARCHIVE', archiveAfterMonths: 36, descriptionVi: 'Bảng lương', descriptionEn: 'Payroll results, payslips, YTD' },
  { category: 'SI_RECORD', paramKey: 'RETENTION.SI_RECORD_YEARS', years: null, resolved: false, anchor: 'EMPLOYMENT_END', action: 'RETAIN', archiveAfterMonths: null, descriptionVi: 'BHXH', descriptionEn: 'SI contribution history and declarations' },
];

describe('RetentionPage', () => {
  it('lists the retention classes and archives old result lines after confirmation', async () => {
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/retention/policies`, () => HttpResponse.json(policies)),
      http.post(`${API}/payroll/retention/archive`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ beforeMonth: '2023-12-01', runs: 3, employees: 120 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RetentionPage />);
    expect(await screen.findByText('Payroll results, payslips, YTD')).toBeInTheDocument();
    expect(screen.getByText('10 years')).toBeInTheDocument();
    expect(screen.getByText('Not set – kept')).toBeInTheDocument();
    expect(screen.getByText('End of employment')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Archive' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    const expected = dayjs().startOf('month').subtract(36, 'month').format('YYYY-MM-DD');
    await waitFor(() => expect(body).toEqual({ beforeMonth: expected }));
    expect(await screen.findByText('3 runs archived (120 employees).')).toBeInTheDocument();
  });

  it('hides archiving without the archive permission', async () => {
    server.use(...lookups, http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.RETENTION_VIEW))), http.get(`${API}/payroll/retention/policies`, () => HttpResponse.json([])));
    await changeLanguage('en');
    renderPage(<RetentionPage />);
    expect(await screen.findByText('Retention')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Archive' })).not.toBeInTheDocument());
  });
});
